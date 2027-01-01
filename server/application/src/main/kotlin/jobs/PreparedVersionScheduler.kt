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
package anystream.jobs

import anystream.db.PreparedVersionDao
import anystream.db.QueuedVersion
import anystream.db.ReadyVersion
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.media.scanner.MediaFileScanner
import anystream.models.MediaLinkId
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.PreparedVersionProgress
import anystream.service.stream.StreamService
import anystream.service.stream.fileVersion
import anystream.service.stream.prepared.PreparedVersionEncoder
import anystream.service.stream.prepared.PreparedVersionException
import anystream.service.stream.prepared.PreparedVersionFiles
import anystream.settings.ServerSettings
import anystream.util.ignoreFailure
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.io.path.moveTo
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val BYTES_PER_GB = 1_000_000_000L

/** What is left on the disk for everything else. */
private const val MIN_FREE_SPACE = 2 * BYTES_PER_GB

/** How often files that can't be read or lack space at the moment are tried again, and outdated ones are searched. */
private val CHECK_INTERVAL = 5.minutes

/**
 * Converts the ordered versions one after the other, while nobody watches something that is converted. The queue is in
 * the database, so it continues after a restart. A video that was only converted in part starts again then.
 */
@SingleIn(ServerScope::class)
@Inject
class PreparedVersionScheduler(
    private val dao: PreparedVersionDao,
    private val encoder: PreparedVersionEncoder,
    private val files: PreparedVersionFiles,
    private val settings: SettingsDao,
    private val work: BackgroundWork,
    private val streamService: StreamService,
    private val scanner: MediaFileScanner,
    private val fs: FileSystem,
) {
    private class Current(
        val id: Int,
        val mediaLinkId: MediaLinkId,
        val fileName: String,
        val job: Job,
    ) {
        @Volatile
        var progress = 0f

        /** Whether it succeeded, null as long as it is converted and when there was nothing to do. */
        @Volatile
        var result: Boolean? = null
    }

    private class Obstacle(
        val message: String,
        /** Null when something else is converted meanwhile. */
        val reason: ActivityWaitingReason?,
        val until: Instant? = null,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)
    private val cleanUps = Channel<Unit>(Channel.CONFLATED)

    /** A finished file must not be deleted before the database knows it. */
    private val filesLock = Mutex()

    @Volatile
    private var current: Current? = null

    @Volatile
    private var obstacle: Obstacle? = null

    /** How much space the versions need that don't fit at the moment, by their id. */
    private val lackingSpace: MutableMap<Int, Long> = ConcurrentHashMap()

    /** What the last one of them waits for. */
    @Volatile
    private var missingSpace: Obstacle? = null

    /** Also between two attempts of those that lack space, but not while another one is converted. */
    private val currentObstacle: Obstacle?
        get() {
            val running = current
            return obstacle ?: missingSpace?.takeIf { running == null || running.id in lackingSpace }
        }

    /** The file that is read at the moment, null while it waits. */
    val convertedFile: MediaLinkId? get() = current?.takeIf { currentObstacle == null }?.mediaLinkId

    private val meter = WorkMeter()

    /** Also for adding to [lackingSpace], so that [updateState] doesn't remove what was just added. */
    private val meterLock = Mutex()

    /** The versions up to this one had their turn, null when nothing can be converted. */
    @Volatile
    private var lastId: Int? = null

    val state: StateFlow<BackgroundState> get() = meter.state

    /** Why nothing is converted at the moment although there is a queue. */
    val waitingFor: String? get() = currentObstacle?.message

    val progress: PreparedVersionProgress? get() = current?.run { PreparedVersionProgress(id, progress) }

    /** How often to look whether something may be converted. */
    internal var pollInterval = 5.seconds
    internal var currentHour: () -> Int = { LocalTime.now().hour }

    /** Returns how many versions are new in the queue. */
    suspend fun order(
        ids: List<MediaLinkId>,
        quality: VideoQuality,
    ): Int = dao.order(ids, quality).also { onQueueChanged() }

    /** Convert a version again. Returns false when there is none. */
    suspend fun retry(id: Int): Boolean = dao.requeue(id).also { onQueueChanged() }

    /** Also cancels the version when it is converted at the moment. Returns false when there is none. */
    suspend fun delete(id: Int): Boolean = dao.delete(id).also { onVersionsDeleted() }

    suspend fun deleteAll(state: PreparedVersionState) {
        dao.deleteAll(state)
        onVersionsDeleted()
    }

    /** Look again whether there is enough space. */
    fun wakeUp() {
        wakeUps.trySend(Unit)
    }

    private suspend fun onQueueChanged() {
        wakeUps.trySend(Unit)
        updateState()
    }

    private suspend fun onVersionsDeleted() {
        cleanUps.trySend(Unit)
        updateState()
    }

    private suspend fun updateState(
        result: Boolean? = null,
        file: MediaLinkId? = null,
    ) = meterLock.withLock {
        val queued = dao.findQueuedIds()
        lackingSpace.keys.retainAll(queued)
        if (lackingSpace.isEmpty()) missingSpace = null
        val last = lastId
        val obstacle = currentObstacle
        val shown = current?.takeIf { obstacle == null }
        meter.update(
            left = queued.count { it in lackingSpace || (last != null && it > last) },
            current = listOfNotNull(shown?.fileName),
            currentFiles = listOfNotNull(shown?.mediaLinkId),
            waiting = obstacle?.reason,
            waitingUntil = obstacle?.until,
            result = result,
            file = file,
        )
    }

    /** Null without a limit. */
    suspend fun fetchMaxBytes(): Long? =
        settings.get(ServerSettings.OptimizedStorage).takeIf { it > 0 }?.let { (it * BYTES_PER_GB).toLong() }

    suspend fun run() {
        coroutineScope {
            launch { scanner.removedLinks.collect { cleanUps.trySend(Unit) } }
            launch {
                while (true) {
                    logFailures("Failed to remove old prepared versions") { cleanUp() }
                    withTimeoutOrNull(CHECK_INTERVAL) { cleanUps.receive() }
                }
            }
            var position = 0
            while (true) {
                var version: QueuedVersion? = null
                logFailures("Failed to prepare versions") {
                    version = dao.findNext(position)?.takeIf { encoder.isAvailable() }
                    if (version?.let { isStillLackingSpace(it.id) } == true) return@logFailures
                    lastId = position.takeIf { version != null }
                    updateState()
                    version?.let { convert(it) }
                }
                // Those that can't be read or lack space at the moment stay in the queue and don't keep the others from their turn.
                position = version?.id ?: 0
                if (version == null) withTimeoutOrNull(CHECK_INTERVAL) { wakeUps.receive() }
            }
        }
    }

    /** Much cheaper than another turn, as there can be thousands of them. */
    private suspend fun isStillLackingSpace(id: Int): Boolean {
        val neededBytes = lackingSpace[id] ?: return false
        val maxBytes = fetchMaxBytes()
        // It fails when it is its turn.
        if (maxBytes != null && neededBytes > maxBytes) return false
        missingSpace = findMissingSpace(neededBytes) ?: return false
        return true
    }

    private suspend fun logFailures(
        message: String,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error(message, e)
        }
    }

    private suspend fun convert(version: QueuedVersion) {
        val finished = coroutineScope {
            val job = launch(start = CoroutineStart.LAZY) {
                updateState()
                // It can have been deleted before it could be cancelled.
                if (dao.isQueued(version.id)) prepare(version)
            }
            val started = Current(version.id, version.mediaLinkId, fileNameOf(version.filePath), job)
            current = started
            try {
                job.join()
            } finally {
                current = null
                obstacle = null
            }
            started
        }
        updateState(finished.result, finished.mediaLinkId)
    }

    private suspend fun prepare(version: QueuedVersion) {
        val file = fs.getPath(version.filePath)
        // A disconnected disk can come back.
        val fileVersion = file.readVersion() ?: return
        try {
            // The file isn't read again until there is enough space.
            lackingSpace[version.id]?.let { neededBytes -> if (!awaitTurn(version.id, neededBytes)) return }
            val conversion = encoder.plan(file, version.quality) ?: return dao.markUnneeded(version.id)
            if (!awaitTurn(version.id, conversion.maxBytes)) return
            logger.info("Preparing {} in {}", file, version.quality.label)
            val target = files.prepareWork().resolve("${version.id}.mp4")
            coroutineScope {
                val isPaused = MutableStateFlow(false)
                val pausing = launch {
                    while (true) {
                        delay(pollInterval)
                        val newObstacle = findObstacle()
                        isPaused.value = newObstacle != null
                        setObstacle(newObstacle)
                    }
                }
                encoder.convert(conversion, target, isPaused) { current?.progress = it }
                pausing.cancel()
            }
            if (file.readVersion() == fileVersion) finish(version.id, fileVersion, target)
        } catch (e: PreparedVersionException) {
            logger.warn("Failed to prepare {}: {}", file, e.message)
            // A file that is still copied or on a disconnected disk gets another chance.
            if (file.readVersion() == fileVersion) {
                dao.markFailed(version.id, e.message.orEmpty())
                current?.result = false
            }
        } catch (e: IOException) {
            logger.warn("Failed to prepare {}, trying again later: {}", file, e.message)
        } finally {
            ignoreFailure { files.deleteWork() }
        }
    }

    private suspend fun finish(
        id: Int,
        fileVersion: String,
        converted: Path,
    ) {
        val isWanted = filesLock.withLock {
            val target = files.find(id)
            val size = converted.fileSize()
            converted.moveTo(target, REPLACE_EXISTING)
            dao.markReady(id, fileVersion, size).also { if (!it) target.deleteIfExists() }
        }
        if (isWanted) current?.result = true
    }

    private suspend fun setObstacle(newObstacle: Obstacle?) {
        val isChanged = newObstacle?.message != obstacle?.message || newObstacle?.until != obstacle?.until
        obstacle = newObstacle
        if (isChanged) updateState()
    }

    /** Waits until something may be converted. False when there isn't enough space at the moment. */
    private suspend fun awaitTurn(
        id: Int,
        neededBytes: Long,
    ): Boolean {
        while (true) {
            val maxBytes = fetchMaxBytes()
            if (maxBytes != null && neededBytes > maxBytes) {
                throw PreparedVersionException("This version needs up to ${neededBytes.toGb()} GB, over the storage limit")
            }
            // One that is converted already is finished first.
            val newObstacle = findPause() ?: findObstacle()
            setObstacle(newObstacle)
            if (newObstacle == null) break
            delay(pollInterval)
        }
        val missing = findMissingSpace(neededBytes)
        if (missing != null) {
            meterLock.withLock {
                missingSpace = missing
                lackingSpace[id] = neededBytes
            }
        } else if (lackingSpace.remove(id) != null) {
            updateState()
        }
        return missing == null
    }

    private suspend fun findPause(): Obstacle? {
        if (!work.isPaused()) return null
        return Obstacle("Background work is paused.", ActivityWaitingReason.PAUSED, work.pauseState.value.until)
    }

    /** Why nothing may be converted now. */
    private suspend fun findObstacle(): Obstacle? {
        val start = settings.get(ServerSettings.OptimizeFromHour)
        val end = settings.get(ServerSettings.OptimizeUntilHour)
        return when {
            work.isProcessorNeeded -> {
                Obstacle("Waiting for a stream to finish transcoding.", ActivityWaitingReason.TRANSCODING)
            }

            work.isConvertingDownload -> {
                Obstacle("Waiting for a download to finish transcoding.", reason = null)
            }

            !isWithinHours(currentHour(), start, end) -> {
                Obstacle("Waiting until $start:00.", ActivityWaitingReason.SCHEDULE, findNextStart(start, ZonedDateTime.now()))
            }

            else -> {
                null
            }
        }
    }

    private suspend fun findMissingSpace(neededBytes: Long): Obstacle? {
        val maxBytes = fetchMaxBytes()
        val message = when {
            maxBytes != null && dao.fetchUsedBytes() + neededBytes > maxBytes -> {
                "The storage limit for optimized versions is reached. The next one needs up to ${neededBytes.toGb()} GB."
            }

            files.fetchFreeSpace() < neededBytes + MIN_FREE_SPACE -> {
                "The disk is almost full. The next version needs up to ${neededBytes.toGb()} GB."
            }

            else -> {
                return null
            }
        }
        return Obstacle(message, ActivityWaitingReason.DISK_FULL)
    }

    private fun Long.toGb(): Long = (this + BYTES_PER_GB - 1) / BYTES_PER_GB

    /** Remove files whose original was replaced or removed, or whose version was deleted, also while it is converted. */
    private suspend fun cleanUp() =
        filesLock.withLock {
            current?.let { if (!dao.isQueued(it.id)) it.job.cancel() }
            val existing = files.findAll()
            val (kept, outdated) = dao.findAllReady().partition { it.id in existing && !it.isOutdated() }
            outdated.forEach { dao.requeue(it.id) }
            if (outdated.isNotEmpty()) wakeUps.trySend(Unit)
            (existing - kept.map(ReadyVersion::id).toSet())
                .values
                // Tried again later.
                .filterNot(streamService::isPlayingPrepared)
                .forEach { file ->
                    runCatching { file.deleteIfExists() }.onFailure { logger.warn("Failed to delete {}", file, it) }
                }
            if (lackingSpace.isNotEmpty()) wakeUps.trySend(Unit)
        }

    /** The last scan of the library is faster to check, but can be older than the file. */
    private fun ReadyVersion.isOutdated(): Boolean {
        if (scannedVersion == null || scannedVersion == fileVersion) return false
        val version = fs.getPath(filePath).readVersion()
        return version != null && version != fileVersion
    }

    private fun Path.readVersion(): String? =
        try {
            fileVersion()
        } catch (_: IOException) {
            null
        }
}

/** The next time after [now] when it is [hour]. */
internal fun findNextStart(
    hour: Int,
    now: ZonedDateTime,
): Instant {
    val today = now.truncatedTo(ChronoUnit.DAYS).withHour(hour)
    val next = if (today.isAfter(now)) today else today.plusDays(1)
    return Instant.fromEpochMilliseconds(next.toInstant().toEpochMilli())
}

/** The same [start] and [end] mean all day, and an earlier [end] is on the next day. */
internal fun isWithinHours(
    hour: Int,
    start: Int,
    end: Int,
): Boolean =
    when {
        start == end -> true
        start < end -> hour in start..<end
        else -> hour >= start || hour < end
    }
