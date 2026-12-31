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
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.hardware.STALLED_PROBLEM
import anystream.service.stream.encoding.hardware.STALLED_START_PROBLEM
import anystream.util.ObjectId
import anystream.util.ignoreFailure
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers.IO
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
import kotlin.math.abs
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

/** How long another size waits for what was already requested from the previous one. */
private val SIZE_CHANGE_TIMEOUT = 10.seconds
private val SEGMENT_POLL_INTERVAL = 100.milliseconds

/** How much of the processor's time shows that ffmpeg still does something, one that hangs needs almost nothing. */
private val WORKING_CPU_TIME = 20.milliseconds

/** @param isRefused when another file would end the same way, so that players don't try the next one. */
class StreamStartException(
    message: String,
    val isRefused: Boolean = false,
) : Exception(message)

/** What the names of all segments start with, [size] is null when there is only one. */
internal fun segmentName(
    mediaLinkId: MediaLinkId,
    size: Int?,
): String = if (size == null) mediaLinkId.value else "${mediaLinkId.value}-s$size"

@SingleIn(ServerScope::class)
@Inject
class TranscodeSessionManager(
    private val segmentEncoder: SegmentEncoder,
) {
    /** What is converted for one player, in one or several sizes of which only [current] is needed. */
    private class Stream(
        val mediaFile: Path,
        /** Not shared with other streams, so they can't delete each other's files. */
        val outputDir: Path,
        val maxSize: Long,
        createSizes: (Stream) -> List<Session>,
        startSize: Int,
        val activity: SessionActivity?,
    ) {
        val fileStore: FileStore by lazy { outputDir.fileStore() }

        /** Guards all runs, as no player should need more than one encoder. */
        val mutex = Mutex()
        var runCount = 0

        /** False after a hardware encoder failed. */
        var allowHardware = true

        /** Set when playback can't continue. */
        @Volatile
        var failure: String? = null

        val sizes: List<Session> = createSizes(this)

        /** The one that was requested last. */
        @Volatile
        var current: Session = sizes[startSize]

        val encodesVideo: Boolean get() = current.plan.encodesVideo

        fun others(session: Session): List<Session> = sizes.filter { it !== session }
    }

    private class Session(
        val stream: Stream,
        val name: String,
        val plan: StreamPlan,
        initialState: TranscodeSession,
    ) {
        val store = SegmentStore(stream.maxSize)

        /** Stays when segments are deleted, only there for mp4. */
        val header: Path = stream.outputDir.resolve("$name-init.${plan.segmentExtension}")
        val state = MutableStateFlow(initialState)
        var job: Job? = null

        /** The hardware of the last conversion. */
        var deviceId: String? = null

        /** Segments that requests wait for, which can be ahead of the last requested one. */
        val awaited = ConcurrentLinkedQueue<Int>()

        @Volatile
        var pauseAfter = 0

        @Volatile
        var lastRequest = TimeSource.Monotonic.markNow()

        /** Why the last conversion stopped early. */
        @Volatile
        var error: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + IO)
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Less than what requests wait for a segment. */
    internal var stallTimeout = 30.seconds

    /** For hardware that does nothing at all before its first segment, while a player shows no picture yet. */
    internal var startTimeout = 8.seconds

    /** Paused processes keep their memory and hardware encoder, so they are stopped when nobody watches. */
    internal var pauseTimeout = 60.seconds
    internal var maxSessionSize = MAX_SESSION_SIZE
    internal var getFreeSpace: (FileStore) -> Long = FileStore::getUsableSpace
    private val streams = ConcurrentHashMap<PlaybackSessionId, Stream>()

    /** Output directories that still belong to a session, also guards creating and deleting them. */
    private val usedDirs = mutableSetOf<Path>()

    /** What sessions can encode to instead of H.264. */
    suspend fun findEfficientEncoders(): List<EfficientEncoder> = segmentEncoder.findEfficientEncoders()

    // The collections change while they are copied, which toList() can't handle.
    fun allSessionIds(): List<PlaybackSessionId> = ArrayList(streams.keys)

    /** Of the size that is played. */
    fun getSession(id: PlaybackSessionId): TranscodeSession? =
        streams[id]
            ?.current
            ?.state
            ?.value

    /** Also true during the regular pauses of a conversion that is watched. It is stopped when nobody watches. */
    val isEncodingVideo: Boolean
        get() = streams.values.any { stream -> stream.encodesVideo && stream.sizes.any { it.state.value.isActive() } }

    fun getPlan(id: PlaybackSessionId): StreamPlan? = streams[id]?.current?.plan

    /** Empty when there is no such session. */
    fun getSizes(id: PlaybackSessionId): List<StreamPlan> =
        streams[id]
            ?.sizes
            .orEmpty()
            .map(Session::plan)

    fun getFailure(id: PlaybackSessionId): String? = streams[id]?.failure

    /**
     * Start converting at [startAt] and wait for the first segment.
     *
     * @param maxVideoEncodings how many sessions may encode video, 0 for no limit.
     * @param activity gets how fast it is converted.
     * @param sizes all that the player can choose from, starting with [plan]. They have the same segments.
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
        sizes: List<StreamPlan> = listOf(plan),
        activity: SessionActivity? = null,
    ) {
        val startSegment = plan.segmentAt(startAt)
        val sessionDir = outputDir.resolve(ObjectId.next())
        val stream = Stream(
            mediaFile = mediaFile,
            outputDir = sessionDir,
            maxSize = maxSessionSize,
            createSizes = { stream ->
                sizes.mapIndexed { size, plan ->
                    Session(
                        stream = stream,
                        name = segmentName(mediaLinkId, size.takeIf { sizes.size > 1 }),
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
                    )
                }
            },
            startSize = sizes.indexOf(plan),
            activity = activity,
        )
        synchronized(streams) {
            if (stream.encodesVideo && maxVideoEncodings > 0 && streams.values.count { it.encodesVideo } >= maxVideoEncodings) {
                throw StreamStartException("The server has reached its transcoding limit. Try again later.", isRefused = true)
            }
            streams[id] = stream
        }
        try {
            createSessionDir(sessionDir)
            if (!awaitSegment(id, stream.current, startSegment)) {
                throw StreamStartException(stream.failure ?: "Couldn't start the stream. Try again.")
            }
        } catch (e: Throwable) {
            val error = if (e is IOException) StreamStartException("Couldn't start the stream. Try again.") else e
            if (e !== error) logger.error("Failed to start converting $mediaFile", e)
            streams.remove(id)
            withContext(NonCancellable) { stream.close(deleteOutput = true) }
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
                .forEach { file -> ignoreFailure { file.deleteRecursively() } }
            usedDirs.add(sessionDir)
            sessionDir.createDirectories()
        }
    }

    suspend fun getFilePathForSegment(
        id: PlaybackSessionId,
        segmentFile: String,
    ): Path? {
        val stream = streams[id] ?: return null
        val session = stream.sizes.find { it.name == segmentFile.substringBeforeLast('-') } ?: return null
        val validName = "(\\d+|init)\\.${session.plan.segmentExtension}".toRegex()
        val segment = validName.matchEntire(segmentFile.substringAfterLast('-'))?.groupValues?.get(1) ?: return null
        if (segment == "init") return getHeader(id, session)
        if (!awaitSegment(id, session, segment.toIntOrNull() ?: return null)) return null
        return stream.outputDir.resolve(segmentFile).takeIf(Path::exists)
    }

    /** What all mp4 segments of a [size] start with, null when there is no such size. */
    suspend fun getHeader(
        id: PlaybackSessionId,
        size: Int,
    ): Path? = streams[id]?.sizes?.getOrNull(size)?.let { getHeader(id, it) }

    private suspend fun getHeader(
        id: PlaybackSessionId,
        session: Session,
    ): Path? {
        if (!session.plan.isFmp4) return null
        val header = session.header
        // A size that wasn't needed yet has none. The player asks when it changes to it, close to where it is now.
        val position = session.stream.current.store.position
        return header.takeIf { it.exists() || (awaitSegment(id, session, position) && it.exists()) }
    }

    /** An mp4 segment of a [size], null when there is none. */
    suspend fun getSegment(
        id: PlaybackSessionId,
        size: Int,
        segment: Int,
    ): Path? {
        val session = streams[id]?.sizes?.getOrNull(size) ?: return null
        if (!session.plan.isFmp4 || !awaitSegment(id, session, segment)) return null
        return session.findFile(segment)
    }

    /**
     * An mp4 segment in the size that is there already, or in the one that the player uses. For audio, which all sizes
     * have in common and which must not start another encoder.
     */
    suspend fun getSegmentOfAnySize(
        id: PlaybackSessionId,
        segment: Int,
    ): Path? {
        val stream = streams[id] ?: return null
        val current = stream.current
        val other = stream.others(current).find { it.state.value.isSegmentComplete(segment) }
        val finished = other?.takeUnless { current.state.value.isSegmentComplete(segment) }
        finished?.store?.request(segment)
        return finished?.findFile(segment) ?: getSegment(id, stream.sizes.indexOf(current), segment)
    }

    private fun Session.findFile(segment: Int): Path? =
        stream.outputDir.resolve("$name-$segment.${plan.segmentExtension}").takeIf(Path::exists)

    /** Returns false when the segment will not become available. */
    private suspend fun awaitSegment(
        id: PlaybackSessionId,
        session: Session,
        segment: Int,
    ): Boolean {
        if (segment !in session.plan.segmentStarts.indices) return false
        val stream = session.stream
        val hadSegments = session.state.value.transcodedSegments
            .isNotEmpty()
        repeat(if (hadSegments) 2 else 1) {
            val available = withTimeoutOrNull(SEGMENT_TIMEOUT) {
                session.awaited.add(segment)
                try {
                    val start = TimeSource.Monotonic.markNow()
                    while (true) {
                        val isPrepared = stream.mutex.withLock {
                            if (streams[id] !== stream) return@withTimeoutOrNull false
                            prepareSegment(session, segment, waitsForOthers = start.elapsedNow() < SIZE_CHANGE_TIMEOUT)
                        }
                        if (isPrepared) break
                        delay(SEGMENT_POLL_INTERVAL)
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

                streams[id] !== stream -> {
                    return false
                }

                available == null -> {
                    stream.failure = "Transcoding timed out"
                    return false
                }

                // The player moved elsewhere or the file ended earlier than expected.
                session.error == null -> {
                    return false
                }
            }
        }
        stream.failure = "Couldn't transcode this file"
        return false
    }

    /**
     * Make sure a conversion is running that will produce [segment] and enough of the following ones.
     *
     * @return false when another size has to finish something first and [waitsForOthers] is true.
     */
    private suspend fun prepareSegment(
        session: Session,
        segment: Int,
        waitsForOthers: Boolean,
    ): Boolean {
        session.stream.current = session
        session.lastRequest = TimeSource.Monotonic.markNow()
        session.store.request(segment)
        val state = session.state.value
        val completed = state.transcodedSegments.toSet()
        val needed = generateSequence(segment) { it + 1 }.first { it !in completed }
        if (needed > session.plan.lastSegment || needed - segment > MIN_SEGMENTS_AHEAD) return true

        session.pauseAfter = segment + SEGMENTS_AHEAD
        if (state.isActive() && state.isWithinReach(needed)) {
            session.state.update { it.copy(endSegment = session.pauseAfter.coerceAtMost(session.plan.lastSegment)) }
        } else {
            val others = session.stream.others(session)
            // Those that are further away were requested before the player moved elsewhere.
            val isOtherNeeded = others.any { other ->
                other.state.value.isActive() && other.awaited.any { abs(it - segment) <= MAX_SEGMENT_WAIT }
            }
            if (waitsForOthers && isOtherNeeded) return false
            // Also those that are idle already, as their encoder can take a moment to end.
            others.forEach { it.job?.cancelAndJoin() }
            startRun(session, needed)
        }
        return true
    }

    /** Earlier segments are finished or were deleted, the running conversion doesn't write them again. */
    private fun TranscodeSession.isWithinReach(segment: Int): Boolean {
        return segment in lastTranscodedSegment + 1..lastTranscodedSegment + MAX_SEGMENT_WAIT
    }

    @OptIn(DelicateCoroutinesApi::class)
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
                while (true) {
                    try {
                        followRun(session, run)
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        val encoder = run.process.videoEncoder
                        if (encoder?.isHardware != true) throw e
                        val hasOtherWay = run.process.avoidFailure(e)
                        // The header of mp4 segments only fits one codec and encoder, so software can't continue.
                        val hasHeader = session.stream.sizes.any { it.plan.isFmp4 && it.header.exists() }
                        if (!hasOtherWay && (session.plan.usesEfficientCodec || hasHeader)) throw e
                        if (!hasOtherWay) session.stream.allowHardware = false
                        // Requests keep waiting for their segments, so players don't notice.
                        logger.warn("{} failed, converting {} in another way: {}", encoder, session.name, e.message)
                        run.stop()
                        val state = session.state.value
                        val completed = state.transcodedSegments.toSet()
                        val next = generateSequence(state.lastTranscodedSegment + 1) { it + 1 }.first { it !in completed }
                        if (next > session.plan.lastSegment) break
                        // Can't be cancelled before it is known which process to stop.
                        withContext(NonCancellable) { run = createRun(session, next) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.error("Failed to convert ${session.stream.mediaFile}", e)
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
        val runDir = session.stream.outputDir
            .resolve("run-${session.stream.runCount++}")
            .createDirectories()
        val hasHeader = session.plan.isFmp4 && session.header.exists()
        val job = SegmentJob(
            mediaFile = session.stream.mediaFile,
            plan = session.plan,
            name = session.name,
            outputDir = runDir,
            startSegment = startSegment,
            // The header of the software doesn't fit to segments of the hardware either.
            allowHardware = session.stream.allowHardware && (!hasHeader || session.deviceId != null),
            deviceId = session.deviceId.takeIf { hasHeader },
        )
        val process = segmentEncoder.start(job)
        session.deviceId = process.deviceId
        logger.debug("Started segment {} of {}: {}", startSegment, session.name, process.command)
        session.state.update {
            it.copy(
                startSegment = startSegment,
                endSegment = session.pauseAfter.coerceAtMost(session.plan.lastSegment),
                startTime = session.plan.segmentStarts[startSegment].toDouble(SECONDS),
                lastTranscodedSegment = startSegment - 1,
                ffmpegCommand = process.command,
                state = TranscodeSession.State.RUNNING,
                videoEncoder = process.videoEncoder?.codecFor(session.plan.videoTarget),
                isHardwareEncoded = process.videoEncoder?.isHardware == true,
                hardwareSteps = process.hardwareSteps,
            )
        }
        return Run(process, runDir, startSegment)
    }

    private suspend fun followRun(
        session: Session,
        run: Run,
    ) {
        val process = run.process
        val stallCheck = StallCheck(run)
        val pause = Pause()
        var lastTime = TimeSource.Monotonic.markNow()
        while (true) {
            if (session.state.value.state == TranscodeSession.State.RUNNING) session.stream.activity?.addRunning(lastTime.elapsedNow())
            lastTime = TimeSource.Monotonic.markNow()
            val isDone = process.isDone
            if (isDone) process.checkResult()
            publishSegments(session, run.dir, isDone)
            if (isDone) return

            if (process.videoEncoder?.isHardware == true) stallCheck.update(session.state.value)
            // Requests must not count on a conversion that is about to be stopped.
            val isStopped = session.stream.mutex.withLock {
                val isSpaceLow = evictSegments(session, run)
                stopIfLeft(session) || pause.update(session, process, isSpaceLow)
            }
            if (isStopped) return
            delay(SEGMENT_POLL_INTERVAL)
        }
    }

    /** Some drivers hang instead of reporting an error. */
    private inner class StallCheck(
        private val run: Run,
    ) {
        private var written = emptyMap<String, Long>()
        private var lastProgress = TimeSource.Monotonic.markNow()
        private var cpuTime = Duration.ZERO
        private var lastRead = lastProgress

        /** Also when nothing was written, as opening the hardware and reading up to the first picture can take long. */
        private var lastWork = lastProgress

        /** Throws when ffmpeg doesn't do anything anymore. */
        fun update(state: TranscodeSession) {
            val files = run.dir.listDirectoryEntries().associate { it.name to runCatching { it.fileSize() }.getOrDefault(0) }
            if (state.state == TranscodeSession.State.PAUSED || files != written) {
                written = files
                lastProgress = TimeSource.Monotonic.markNow()
                lastWork = lastProgress
            }
            if (lastProgress.elapsedNow() > stallTimeout) throw IOException("$STALLED_PROBLEM $stallTimeout")
            if (state.lastTranscodedSegment >= run.startSegment) return
            // Reading it starts another process on some systems.
            if (lastRead.elapsedNow() > startTimeout / 8) {
                lastRead = TimeSource.Monotonic.markNow()
                val currentCpuTime = run.process.cpuTime ?: cpuTime
                if (currentCpuTime - cpuTime >= WORKING_CPU_TIME) {
                    cpuTime = currentCpuTime
                    lastWork = lastRead
                }
            }
            if (lastWork.elapsedNow() > startTimeout) throw IOException("$STALLED_START_PROBLEM $startTimeout")
        }
    }

    /** Whether the player has gone on with another size and nothing waits for this one anymore. */
    private fun stopIfLeft(session: Session): Boolean {
        if (session.stream.current === session || session.awaited.isNotEmpty()) return false
        session.state.update { it.copy(state = TranscodeSession.State.IDLE) }
        return true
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
        fun isSpaceLow() = runCatching { getFreeSpace(session.stream.fileStore) < MIN_FREE_SPACE }.getOrDefault(false)
        val state = session.state.value
        val isLow = isSpaceLow()
        val others = session.stream.others(session)

        fun otherSize() = others.sumOf { it.store.size }
        others.forEach { other ->
            val excess = if (isLow) Long.MAX_VALUE else session.store.size + otherSize() - session.stream.maxSize
            deleteSegments(other, other.store.evictLeft(excess))
        }
        val evicted = session.store.evict(run.startSegment..state.lastTranscodedSegment, isLow, otherSize())
        deleteSegments(session, evicted)
        return isLow && (evicted.isEmpty() || isSpaceLow())
    }

    private fun deleteSegments(
        session: Session,
        segments: List<Int>,
    ) {
        if (segments.isEmpty()) return
        session.state.update { it.copy(transcodedSegments = it.transcodedSegments - segments.toSet()) }
        segments.forEach { segment ->
            val file = session.stream.outputDir.resolve("${session.name}-$segment.${session.plan.segmentExtension}")
            ignoreFailure { file.deleteIfExists() }
        }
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
        val isFirst = session.state.value.transcodedSegments
            .isEmpty()
        // Players would wait for the rest of a stream that is empty.
        if (isDone && isFirst &&
            segments.all { (_, file) -> file.fileSize() == 0L }
        ) {
            throw IOException("The file has nothing that can be decoded")
        }

        val header = runDir.resolve("${session.name}-init.$extension")
        if (session.plan.isHeaderInSegment) segments.forEach { (_, file) -> file.splitHeader(header) }
        if (header.exists()) header.publish(session.stream.outputDir)
        segments.forEach { (segment, file) ->
            val size = file.fileSize()
            file.publish(session.stream.outputDir)
            session.store.add(segment, size)
            session.stream.activity?.addConverted(session.plan.segmentDuration(segment))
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
        val stream = streams.remove(id) ?: return
        logger.debug("Stopping session: id={}, deleteOutput={}", id, deleteOutput)
        stream.close(deleteOutput)
    }

    private suspend fun Stream.close(deleteOutput: Boolean) {
        try {
            mutex.withLock { sizes.forEach { it.job?.cancelAndJoin() } }
        } finally {
            if (deleteOutput) ignoreFailure { outputDir.deleteRecursively() }
            synchronized(usedDirs) {
                usedDirs.remove(outputDir)
                // Only succeeds when no other session is using it.
                if (deleteOutput) ignoreFailure { outputDir.parent.deleteIfExists() }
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
