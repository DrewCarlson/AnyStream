/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.service.stream

import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.PlaybackSessionId
import anystream.models.TranscodeSession
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileStore
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.fileStore
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.TimeSource

/** Continue converting when fewer segments than this are ready. */
private const val MIN_SEGMENTS_AHEAD = 10

/** Wait for a running conversion to reach segments this close, restart it for others. */
private const val MAX_SEGMENT_WAIT = 5

/** Free space to leave for others. */
private const val MIN_FREE_SPACE = 500_000_000L

private val SEGMENT_TIMEOUT = 90.seconds
private val SEGMENT_POLL_INTERVAL = 100.milliseconds

class StreamStartException(
    message: String,
) : Exception(message)

@SingleIn(ServerScope::class)
@Inject
class TranscodeSessionManager(
    private val segmentEncoder: SegmentEncoder,
) {
    private class Session(
        val name: String,
        val mediaFile: Path,
        /** Not shared with other sessions, so they can't delete each other's files. */
        val outputDir: Path,
        val plan: StreamPlan,
        initialState: TranscodeSession,
        maxSize: Long,
    ) {
        val encodesVideo = plan.info.video != null && !plan.copyVideo
        val store = SegmentStore(maxSize)
        val fileStore: FileStore by lazy { outputDir.fileStore() }
        val state = MutableStateFlow(initialState)
        val mutex = Mutex()
        var job: Job? = null
        var runCount = 0

        /** False after a hardware encoder failed. */
        var allowHardware = true

        /** Segments that requests wait for, which can be ahead of the last requested one. */
        val awaited = ConcurrentLinkedQueue<Int>()

        @Volatile
        var pauseAfter = 0

        @Volatile
        var lastRequest = TimeSource.Monotonic.markNow()

        /** Why the last conversion stopped early. */
        @Volatile
        var error: String? = null

        /** Set when playback can't continue. */
        @Volatile
        var failure: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + IO)
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Less than what requests wait for a segment. */
    internal var stallTimeout = 30.seconds

    /** Paused processes keep their memory and hardware encoder, so they are stopped when nobody watches. */
    internal var pauseTimeout = 60.seconds
    internal var maxSessionSize = MAX_SESSION_SIZE
    internal var getFreeSpace: (FileStore) -> Long = FileStore::getUsableSpace
    private val sessions = ConcurrentHashMap<PlaybackSessionId, Session>()

    /** Output directories that still belong to a session, also guards creating and deleting them. */
    private val usedDirs = mutableSetOf<Path>()

    // The collections change while they are copied, which toList() can't handle.
    fun allSessionIds(): List<PlaybackSessionId> = ArrayList(sessions.keys)

    fun getSession(id: PlaybackSessionId): TranscodeSession? =
        sessions[id]
            ?.state
            ?.value

    /** Also true during the regular pauses of a conversion that is watched. It is stopped when nobody watches. */
    val isEncodingVideo: Boolean
        get() = sessions.values.any { it.encodesVideo && it.state.value.isActive() }

    fun getPlan(id: PlaybackSessionId): StreamPlan? = sessions[id]?.plan

    fun getFailure(id: PlaybackSessionId): String? = sessions[id]?.failure

    /**
     * Start converting at [startAt] and wait for the first segment.
     *
     * @param maxVideoEncodings how many sessions may encode video, 0 for no limit.
     * @throws StreamStartException when it can't be converted.
     */
    suspend fun startSession(
        id: PlaybackSessionId,
        mediaLinkId: MediaLinkId,
        mediaFile: Path,
        outputDir: Path,
        plan: StreamPlan,
        startAt: Duration,
        maxVideoEncodings: Int = 0,
    ) {
        val startSegment = plan.segmentAt(startAt)
        val sessionDir = outputDir.resolve(ObjectId.next())
        val session = Session(
            name = mediaLinkId.value,
            mediaFile = mediaFile,
            outputDir = sessionDir,
            plan = plan,
            initialState = TranscodeSession(
                sessionId = id,
                mediaLinkId = mediaLinkId,
                mediaPath = mediaFile.toString(),
                outputPath = sessionDir.toString(),
                ffmpegCommand = "",
                runtime = plan.runtime.toDouble(SECONDS),
                segmentCount = plan.segmentStarts.size,
                segmentLength = plan.segmentStarts.indices.maxOf { plan.segmentDuration(it).inWholeSeconds.toInt() },
                startSegment = startSegment,
                endSegment = startSegment,
                startTime = plan.segmentStarts[startSegment].toDouble(SECONDS),
                endTime = plan.runtime.toDouble(SECONDS),
                lastTranscodedSegment = startSegment - 1,
                state = TranscodeSession.State.IDLE,
                transcodedSegments = emptyList(),
                transcodeDecision = plan.decision,
            ),
            maxSize = maxSessionSize,
        )
        synchronized(sessions) {
            if (session.encodesVideo && maxVideoEncodings > 0 && sessions.values.count { it.encodesVideo } >= maxVideoEncodings) {
                throw StreamStartException("The server is already converting as many videos as it may. Try again later.")
            }
            sessions[id] = session
        }
        try {
            createSessionDir(sessionDir)
            if (!awaitSegment(id, session, startSegment)) {
                throw StreamStartException(session.failure ?: "The stream could not be started")
            }
        } catch (e: Throwable) {
            val error = if (e is IOException) StreamStartException("The stream could not be started") else e
            if (e !== error) logger.error("Failed to start converting $mediaFile", e)
            sessions.remove(id)
            withContext(NonCancellable) { session.close(deleteOutput = true) }
            throw error
        }
    }

    private fun createSessionDir(sessionDir: Path) {
        synchronized(usedDirs) {
            // Remove what was left behind by a crash.
            val outputDir = sessionDir.parent.createDirectories()
            outputDir
                .listDirectoryEntries()
                .filter { it !in usedDirs }
                .forEach { file -> runCatching { file.deleteRecursively() } }
            usedDirs.add(sessionDir)
            sessionDir.createDirectories()
        }
    }

    suspend fun getFilePathForSegment(
        id: PlaybackSessionId,
        segmentFile: String,
    ): Path? {
        val session = sessions[id] ?: return null
        val validName = "${Regex.escape(session.name)}-(\\d+|init)\\.${session.plan.segmentExtension}".toRegex()
        val segment = validName.matchEntire(segmentFile)?.groupValues?.get(1) ?: return null
        if (segment != "init" && !awaitSegment(id, session, segment.toIntOrNull() ?: return null)) return null
        return session.outputDir.resolve(segmentFile).takeIf(Path::exists)
    }

    /** Returns false when the segment will not become available. */
    private suspend fun awaitSegment(
        id: PlaybackSessionId,
        session: Session,
        segment: Int,
    ): Boolean {
        if (segment !in session.plan.segmentStarts.indices) return false
        val hadSegments = session.state.value.transcodedSegments
            .isNotEmpty()
        repeat(if (hadSegments) 2 else 1) {
            val available = withTimeoutOrNull(SEGMENT_TIMEOUT) {
                session.awaited.add(segment)
                try {
                    session.mutex.withLock {
                        if (sessions[id] !== session) return@withTimeoutOrNull false
                        prepareSegment(session, segment)
                    }
                    session.state
                        .first { it.isSegmentComplete(segment) || !it.isActive() || !it.isWithinReach(segment) }
                        .isSegmentComplete(segment)
                } finally {
                    session.awaited.remove(segment)
                }
            }
            when {
                available == true -> {
                    return true
                }

                sessions[id] !== session -> {
                    return false
                }

                available == null -> {
                    session.failure = "Timed out while converting the file"
                    return false
                }

                // The player moved elsewhere or the file ended earlier than expected.
                session.error == null -> {
                    return false
                }
            }
        }
        session.failure = "The file could not be converted"
        return false
    }

    /** Make sure a conversion is running that will produce [segment] and enough of the following ones. */
    private suspend fun prepareSegment(
        session: Session,
        segment: Int,
    ) {
        session.lastRequest = TimeSource.Monotonic.markNow()
        session.store.request(segment)
        val state = session.state.value
        val completed = state.transcodedSegments.toSet()
        val needed = generateSequence(segment) { it + 1 }.first { it !in completed }
        if (needed > session.plan.lastSegment || needed - segment > MIN_SEGMENTS_AHEAD) return

        session.pauseAfter = segment + SEGMENTS_AHEAD
        if (state.isActive() && state.isWithinReach(needed)) {
            session.state.update { it.copy(endSegment = session.pauseAfter.coerceAtMost(session.plan.lastSegment)) }
        } else {
            startRun(session, needed)
        }
    }

    /** Earlier segments are finished or were deleted, the running conversion doesn't write them again. */
    private fun TranscodeSession.isWithinReach(segment: Int): Boolean {
        return segment in lastTranscodedSegment + 1..lastTranscodedSegment + MAX_SEGMENT_WAIT
    }

    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    private suspend fun startRun(
        session: Session,
        startSegment: Int,
    ) {
        session.job?.cancelAndJoin()
        session.error = null
        var run = createRun(session, startSegment)
        // Atomic, as ffmpeg has to be stopped even when this is cancelled before it begins.
        session.job = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                try {
                    followRun(session, run)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val encoder = run.process.videoEncoder
                    if (encoder?.isHardware != true) throw e
                    // Requests keep waiting for their segments, so players don't notice.
                    logger.warn("{} failed, converting {} in software: {}", encoder, session.name, e.message)
                    session.allowHardware = false
                    run.stop()
                    val state = session.state.value
                    val completed = state.transcodedSegments.toSet()
                    val next = generateSequence(state.lastTranscodedSegment + 1) { it + 1 }.first { it !in completed }
                    if (next <= session.plan.lastSegment) {
                        // Can't be cancelled before it is known which process to stop.
                        withContext(NonCancellable) { run = createRun(session, next) }
                        followRun(session, run)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.error("Failed to convert ${session.mediaFile}", e)
                session.error = e.message ?: e.toString()
            } finally {
                run.stop()
                session.state.update { it.copy(state = TranscodeSession.State.IDLE) }
            }
        }
    }

    private class Run(
        val process: SegmentProcess,
        val dir: Path,
        val startSegment: Int,
    ) {
        suspend fun stop() =
            withContext(NonCancellable) {
                process.kill()
                withTimeoutOrNull(5.seconds) { while (!process.isDone) delay(20.milliseconds) }
                runCatching { dir.deleteRecursively() }
            }
    }

    private suspend fun createRun(
        session: Session,
        startSegment: Int,
    ): Run {
        // Only finished segments are moved out of this directory.
        val runDir = session.outputDir.resolve("run-${session.runCount++}").createDirectories()
        val job = SegmentJob(session.mediaFile, session.plan, session.name, runDir, startSegment, session.allowHardware)
        val process = segmentEncoder.start(job)
        logger.debug("Started segment {} of {}: {}", startSegment, session.name, process.command)
        session.state.update {
            it.copy(
                startSegment = startSegment,
                endSegment = session.pauseAfter.coerceAtMost(session.plan.lastSegment),
                startTime = session.plan.segmentStarts[startSegment].toDouble(SECONDS),
                lastTranscodedSegment = startSegment - 1,
                ffmpegCommand = process.command,
                state = TranscodeSession.State.RUNNING,
                videoEncoder = process.videoEncoder?.codec,
                isHardwareEncoded = process.videoEncoder?.isHardware == true,
            )
        }
        return Run(process, runDir, startSegment)
    }

    private suspend fun followRun(
        session: Session,
        run: Run,
    ) {
        val process = run.process
        var written = emptyMap<String, Long>()
        var lastProgress = TimeSource.Monotonic.markNow()
        val pause = Pause()
        while (true) {
            val isDone = process.isDone
            if (isDone) process.checkResult()
            publishSegments(session, run.dir, isDone)
            if (isDone) return

            val state = session.state.value
            val isPaused = state.state == TranscodeSession.State.PAUSED
            if (process.videoEncoder?.isHardware == true) {
                val files = run.dir.listDirectoryEntries().associate { it.name to runCatching { it.fileSize() }.getOrDefault(0) }
                if (isPaused || files != written) {
                    written = files
                    lastProgress = TimeSource.Monotonic.markNow()
                } else if (lastProgress.elapsedNow() > stallTimeout) {
                    // Some drivers hang instead of reporting an error.
                    throw IOException("Nothing was written for $stallTimeout")
                }
            }
            // Requests must not count on a conversion that is about to be stopped.
            val isStopped = session.mutex.withLock {
                val isSpaceLow = evictSegments(session, run)
                pause.update(session, process, isSpaceLow)
            }
            if (isStopped) return
            delay(SEGMENT_POLL_INTERVAL)
        }
    }

    private inner class Pause {
        private var start = TimeSource.Monotonic.markNow()
        private var firstSegment = 0

        /** Pause or continue [process], returns true when it should be stopped instead. */
        fun update(
            session: Session,
            process: SegmentProcess,
            isSpaceLow: Boolean,
        ): Boolean {
            val state = session.state.value
            val ready = state.lastTranscodedSegment
            // Still convert what the player waits for, on small disks there is never more space.
            val position = maxOf(session.store.position, session.awaited.maxOrNull() ?: 0)
            val last = if (isSpaceLow) minOf(session.pauseAfter, position + MAX_SEGMENT_WAIT) else session.pauseAfter
            val continueBelow = if (isSpaceLow) last else last - MIN_SEGMENTS_AHEAD
            if (state.state != TranscodeSession.State.PAUSED) {
                if (ready < last) return false
                process.setPaused(true)
                start = TimeSource.Monotonic.markNow()
                firstSegment = ready
                session.state.update { it.copy(state = TranscodeSession.State.PAUSED) }
            } else if (ready < continueBelow) {
                process.setPaused(false)
                session.state.update { it.copy(state = TranscodeSession.State.RUNNING) }
            } else {
                // Not every ffmpeg can be paused on Windows.
                val ignoresPause = ready - firstSegment > SEGMENTS_AHEAD
                val isAbandoned = minOf(start.elapsedNow(), session.lastRequest.elapsedNow()) >= pauseTimeout
                if (!ignoresPause && !isAbandoned) return false
                session.state.update { it.copy(state = TranscodeSession.State.IDLE) }
                return true
            }
            return false
        }
    }

    /** Delete what isn't needed soon, returns whether there is still little space. */
    private fun evictSegments(
        session: Session,
        run: Run,
    ): Boolean {
        fun isSpaceLow() = runCatching { getFreeSpace(session.fileStore) < MIN_FREE_SPACE }.getOrDefault(false)
        val state = session.state.value
        val isLow = isSpaceLow()
        val evicted = session.store.evict(run.startSegment..state.lastTranscodedSegment, isLow).toSet()
        if (evicted.isEmpty()) return isLow
        session.state.update { it.copy(transcodedSegments = it.transcodedSegments - evicted) }
        evicted.forEach { segment ->
            runCatching { session.outputDir.resolve("${session.name}-$segment.${session.plan.segmentExtension}").deleteIfExists() }
        }
        return isLow && isSpaceLow()
    }

    /** Segments are written in order, so all but the newest are finished. */
    private fun publishSegments(
        session: Session,
        runDir: Path,
        isDone: Boolean,
    ) {
        val extension = session.plan.segmentExtension
        val segmentName = "${Regex.escape(session.name)}-(\\d+)\\.$extension".toRegex()
        val segments = runDir
            .listDirectoryEntries()
            .mapNotNull { file ->
                segmentName
                    .matchEntire(file.name)
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
                    ?.let { it to file }
            }.sortedBy { it.first }
            .dropLast(if (isDone) 0 else 1)
        if (segments.isEmpty()) return

        val header = runDir.resolve("${session.name}-init.$extension")
        if (session.plan.isHeaderInSegment) segments.forEach { (_, file) -> file.splitHeader(header) }
        if (header.exists()) header.publish(session.outputDir)
        segments.forEach { (segment, file) ->
            val size = file.fileSize()
            file.publish(session.outputDir)
            session.store.add(segment, size)
        }
        session.state.update { state ->
            state.copy(
                transcodedSegments = (state.transcodedSegments + segments.map { it.first }).distinct(),
                lastTranscodedSegment = segments.last().first,
            )
        }
    }

    private fun Path.publish(directory: Path) {
        val target = directory.resolve(name)
        if (target.exists()) deleteIfExists() else moveTo(target)
    }

    suspend fun stopSession(
        id: PlaybackSessionId,
        deleteOutput: Boolean,
    ) {
        val session = sessions.remove(id) ?: return
        logger.debug("Stopping session: id={}, deleteOutput={}", id, deleteOutput)
        session.close(deleteOutput)
    }

    private suspend fun Session.close(deleteOutput: Boolean) {
        try {
            mutex.withLock { job?.cancelAndJoin() }
        } finally {
            if (deleteOutput) runCatching { outputDir.deleteRecursively() }
            synchronized(usedDirs) {
                usedDirs.remove(outputDir)
                // Only succeeds when no other session is using it.
                if (deleteOutput) runCatching { outputDir.parent.deleteIfExists() }
            }
        }
    }

    suspend fun stopAll() =
        coroutineScope {
            allSessionIds().forEach { id ->
                launch {
                    try {
                        stopSession(id, deleteOutput = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        logger.error("Failed to stop session $id", e)
                    }
                }
            }
        }
}
