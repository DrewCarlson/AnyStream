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
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TranscodeSession
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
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
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Segments to prepare ahead of the last requested one, before pausing. */
private const val SEGMENTS_AHEAD = 20

/** Continue converting when fewer segments than this are ready. */
private const val MIN_SEGMENTS_AHEAD = 10

/** Wait for a running conversion to reach segments this close, restart it for others. */
private const val MAX_SEGMENT_WAIT = 5

private val SEGMENT_TIMEOUT = 90.seconds
private val SEGMENT_POLL_INTERVAL = 100.milliseconds

class StreamStartException(
    message: String,
) : Exception(message)

@SingleIn(ServerScope::class)
@Inject
class TranscodeSessionManager(
    private val segmentEncoder: SegmentEncoder,
    private val queries: StreamServiceQueries,
) {
    private class Session(
        val name: String,
        val mediaFile: Path,
        val outputDir: Path,
        val plan: StreamPlan,
        initialState: TranscodeSession,
    ) {
        val state = MutableStateFlow(initialState)
        val mutex = Mutex()
        var job: Job? = null
        var runCount = 0

        @Volatile
        var pauseAfter = 0

        /** Why the last conversion stopped early. */
        @Volatile
        var error: String? = null

        /** Set when playback can't continue. */
        @Volatile
        var failure: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + IO)
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val sessions = ConcurrentHashMap<PlaybackStateId, Session>()
    private val newPlaybackStates = ConcurrentHashMap<PlaybackStateId, PlaybackState>()

    fun allSessionIds(): List<PlaybackStateId> = sessions.keys.toList()

    fun temporaryPlaybackStates(): List<PlaybackState> = newPlaybackStates.values.toList()

    fun getSessionMap(): Map<PlaybackStateId, TranscodeSession> = sessions.mapValues { it.value.state.value }

    fun getPlan(token: PlaybackStateId): StreamPlan? = sessions[token]?.plan

    fun getFailure(token: PlaybackStateId): String? = sessions[token]?.failure

    /**
     * Start converting at [startAt] and wait for the first segment.
     *
     * @throws StreamStartException when it can't be converted.
     */
    suspend fun startSession(
        token: PlaybackStateId,
        mediaLinkId: MediaLinkId,
        mediaFile: Path,
        outputDir: Path,
        plan: StreamPlan,
        startAt: Duration,
        initialState: PlaybackState?,
    ) {
        val startSegment = plan.segmentAt(startAt)
        val newSession = Session(
            name = mediaLinkId.value,
            mediaFile = mediaFile,
            outputDir = outputDir,
            plan = plan,
            initialState = TranscodeSession(
                token = token,
                mediaLinkId = mediaLinkId,
                mediaPath = mediaFile.toString(),
                outputPath = outputDir.toString(),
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
        val session = sessions.putIfAbsent(token, newSession) ?: newSession
        try {
            if (session === newSession) {
                initialState?.let { newPlaybackStates[token] = it }
                // Segments left behind by a crash may have been cut differently.
                outputDir.deleteRecursively()
                outputDir.createDirectories()
            }
            if (!awaitSegment(token, session, session.plan.segmentAt(startAt))) {
                throw StreamStartException(session.failure ?: "The stream could not be started")
            }
        } catch (e: Throwable) {
            if (session === newSession) {
                withContext(NonCancellable) { stopSession(token, deleteOutput = true) }
            }
            throw e
        }
    }

    suspend fun getFilePathForSegment(
        token: PlaybackStateId,
        segmentFile: String,
    ): Path? {
        val session = sessions[token] ?: return null
        val validName = "${Regex.escape(session.name)}-(\\d+|init)\\.${session.plan.segmentExtension}".toRegex()
        val id = validName.matchEntire(segmentFile)?.groupValues?.get(1) ?: return null
        if (id != "init" && !awaitSegment(token, session, id.toIntOrNull() ?: return null)) return null
        return session.outputDir.resolve(segmentFile).takeIf(Path::exists)
    }

    /** Returns false when the segment will not become available. */
    private suspend fun awaitSegment(
        token: PlaybackStateId,
        session: Session,
        segment: Int,
    ): Boolean {
        if (segment !in session.plan.segmentStarts.indices) return false
        val hadSegments = session.state.value.transcodedSegments
            .isNotEmpty()
        repeat(if (hadSegments) 2 else 1) {
            val available = withTimeoutOrNull(SEGMENT_TIMEOUT) {
                session.mutex.withLock {
                    if (sessions[token] !== session) return@withTimeoutOrNull false
                    prepareSegment(session, segment)
                }
                session.state
                    .first { it.isSegmentComplete(segment) || !it.isActive() || !it.isWithinReach(segment) }
                    .isSegmentComplete(segment)
            }
            when {
                available == true -> {
                    return true
                }

                sessions[token] !== session -> {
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

    private fun TranscodeSession.isWithinReach(segment: Int): Boolean {
        return segment in startSegment..(lastTranscodedSegment + MAX_SEGMENT_WAIT)
    }

    private suspend fun startRun(
        session: Session,
        startSegment: Int,
    ) {
        session.job?.cancelAndJoin()
        session.error = null
        // Only finished segments are moved out of this directory.
        val runDir = session.outputDir.resolve("run-${session.runCount++}").createDirectories()
        val job = SegmentJob(session.mediaFile, session.plan, session.name, runDir, startSegment)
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
            )
        }
        session.job = scope.launch {
            try {
                followRun(session, runDir, process)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.error("Failed to convert ${session.mediaFile}", e)
                session.error = e.message ?: e.toString()
            } finally {
                withContext(NonCancellable) {
                    process.kill()
                    withTimeoutOrNull(5.seconds) { while (!process.isDone) delay(20.milliseconds) }
                    runCatching { runDir.deleteRecursively() }
                }
                session.state.update { it.copy(state = TranscodeSession.State.IDLE) }
            }
        }
    }

    private suspend fun followRun(
        session: Session,
        runDir: Path,
        process: SegmentProcess,
    ) {
        while (true) {
            val isDone = process.isDone
            if (isDone) process.checkResult()
            publishSegments(session, runDir, isDone)
            if (isDone) return

            val state = session.state.value
            val isPaused = state.state == TranscodeSession.State.PAUSED
            val ready = state.lastTranscodedSegment
            if (!isPaused && ready >= session.pauseAfter) {
                process.setPaused(true)
                session.state.update { it.copy(state = TranscodeSession.State.PAUSED) }
            } else if (isPaused && ready < session.pauseAfter - MIN_SEGMENTS_AHEAD) {
                process.setPaused(false)
                session.state.update { it.copy(state = TranscodeSession.State.RUNNING) }
            }
            delay(SEGMENT_POLL_INTERVAL)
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

        val header = runDir.resolve("${session.name}-init.$extension")
        if (header.exists()) header.publish(session.outputDir)
        segments.forEach { (_, file) -> file.publish(session.outputDir) }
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
        token: PlaybackStateId,
        deleteOutput: Boolean,
    ) {
        logger.debug("Stopping session: token={}, deleteOutput={}", token, deleteOutput)
        newPlaybackStates.remove(token)
        val session = sessions.remove(token) ?: return
        session.mutex.withLock { session.job?.cancelAndJoin() }

        // Delete the PlaybackState if playback hasn't reached threshold
        val state = queries.fetchPlaybackStateById(token)
        if (state?.position?.isPastThreshold() == false) {
            queries.deletePlaybackState(state.id)
        }

        if (deleteOutput) session.outputDir.deleteRecursively()
    }

    suspend fun stopAll() {
        allSessionIds().forEach { stopSession(it, deleteOutput = true) }
    }

    fun updateState(
        id: PlaybackStateId,
        position: Duration,
    ) {
        newPlaybackStates.computeIfPresent(id) { _, existing ->
            existing.copy(position = position)
        }
    }

    fun removeTemporaryState(id: PlaybackStateId) {
        newPlaybackStates.remove(id)
    }
}
