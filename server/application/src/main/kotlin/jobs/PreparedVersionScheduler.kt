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
import anystream.models.api.PreparedVersionProgress
import anystream.service.stream.StreamService
import anystream.service.stream.fileVersion
import anystream.service.stream.prepared.PreparedVersionEncoder
import anystream.service.stream.prepared.PreparedVersionException
import anystream.service.stream.prepared.PreparedVersionFiles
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
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.io.path.moveTo
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val BYTES_PER_GB = 1_000_000_000L
private const val DEFAULT_MAX_GB = 100

/** What is left on the disk for everything else. */
private const val MIN_FREE_SPACE = 2 * BYTES_PER_GB

/** How often files that can't be read at the moment are tried again, and outdated ones are searched. */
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
        val job: Job,
    ) {
        @Volatile
        var progress = 0f
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)
    private val cleanUps = Channel<Unit>(Channel.CONFLATED)

    /** A finished file must not be deleted before the database knows it. */
    private val filesLock = Mutex()

    @Volatile
    private var current: Current? = null

    /** Why nothing is converted at the moment although there is a queue. */
    @Volatile
    var waitingFor: String? = null
        private set

    val progress: PreparedVersionProgress? get() = current?.run { PreparedVersionProgress(id, progress) }

    /** How often to look whether something may be converted. */
    internal var pollInterval = 5.seconds
    internal var currentHour: () -> Int = { LocalTime.now().hour }

    /** Returns how many versions are new in the queue. */
    suspend fun order(
        ids: List<MediaLinkId>,
        quality: VideoQuality,
    ): Int = dao.order(ids, quality).also { wakeUps.trySend(Unit) }

    /** Convert a version again. Returns false when there is none. */
    suspend fun retry(id: Int): Boolean = dao.requeue(id).also { wakeUps.trySend(Unit) }

    /** Also cancels the version when it is converted at the moment. Returns false when there is none. */
    suspend fun delete(id: Int): Boolean = dao.delete(id).also { cleanUps.trySend(Unit) }

    suspend fun deleteAll(state: PreparedVersionState) {
        dao.deleteAll(state)
        cleanUps.trySend(Unit)
    }

    /** Null without a limit. */
    suspend fun fetchMaxBytes(): Long? = settings.getInt("prepared.max_gb", DEFAULT_MAX_GB).takeIf { it > 0 }?.times(BYTES_PER_GB)

    suspend fun run() {
        coroutineScope {
            launch { scanner.removedLinks.collect { cleanUps.trySend(Unit) } }
            launch {
                while (true) {
                    logFailures("Failed to remove old prepared versions") { cleanUp() }
                    withTimeoutOrNull(CHECK_INTERVAL) { cleanUps.receive() }
                }
            }
            var lastId = 0
            while (true) {
                var version: QueuedVersion? = null
                logFailures("Failed to prepare versions") {
                    version = dao.findNext(lastId)?.takeIf { encoder.isAvailable() }
                    version?.let { convert(it) }
                }
                // Those that can't be read at the moment stay in the queue and don't keep the others from their turn.
                lastId = version?.id ?: 0
                if (version == null) withTimeoutOrNull(CHECK_INTERVAL) { wakeUps.receive() }
            }
        }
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

    private suspend fun convert(version: QueuedVersion) =
        coroutineScope {
            val job = launch(start = CoroutineStart.LAZY) {
                // It can have been deleted before it could be cancelled.
                if (dao.isQueued(version.id)) prepare(version)
            }
            current = Current(version.id, job)
            try {
                job.join()
            } finally {
                current = null
                waitingFor = null
            }
        }

    private suspend fun prepare(version: QueuedVersion) {
        val file = fs.getPath(version.filePath)
        // A disconnected disk can come back.
        val fileVersion = file.readVersion() ?: return
        try {
            val conversion = encoder.plan(file, version.quality) ?: return dao.markUnneeded(version.id)
            awaitTurn(conversion.maxBytes)
            logger.info("Preparing {} in {}", file, version.quality.label)
            val target = files.prepareWork().resolve("${version.id}.mp4")
            coroutineScope {
                val isPaused = MutableStateFlow(false)
                val pausing = launch {
                    while (true) {
                        delay(pollInterval)
                        waitingFor = findObstacle()
                        isPaused.value = waitingFor != null
                    }
                }
                encoder.convert(conversion, target, isPaused) { current?.progress = it }
                pausing.cancel()
            }
            if (file.readVersion() == fileVersion) finish(version.id, fileVersion, target)
        } catch (e: PreparedVersionException) {
            logger.warn("Failed to prepare {}: {}", file, e.message)
            // A file that is still copied or on a disconnected disk gets another chance.
            if (file.readVersion() == fileVersion) dao.markFailed(version.id, e.message.orEmpty())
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
        filesLock.withLock {
            val target = files.find(id)
            val size = converted.fileSize()
            converted.moveTo(target, REPLACE_EXISTING)
            if (!dao.markReady(id, fileVersion, size)) target.deleteIfExists()
        }
    }

    private suspend fun awaitTurn(neededBytes: Long) {
        val maxBytes = fetchMaxBytes()
        if (maxBytes != null && neededBytes > maxBytes) {
            throw PreparedVersionException("This version needs up to ${neededBytes.toGb()} GB, over the storage limit")
        }
        while (true) {
            val reason = findObstacle() ?: findMissingSpace(neededBytes)
            waitingFor = reason
            if (reason == null) return
            delay(pollInterval)
        }
    }

    /** Why nothing may be converted now. */
    private suspend fun findObstacle(): String? {
        val start = settings.getInt("prepared.start_hour", 0)
        val end = settings.getInt("prepared.end_hour", 0)
        return when {
            work.isProcessorNeeded -> "Waiting for a stream to finish transcoding."
            work.isConvertingDownload -> "Waiting for a download to finish transcoding."
            !isWithinHours(currentHour(), start, end) -> "Waiting until $start:00."
            else -> null
        }
    }

    private suspend fun findMissingSpace(neededBytes: Long): String? {
        val maxBytes = fetchMaxBytes()
        return when {
            maxBytes != null && dao.fetchUsedBytes() + neededBytes > maxBytes -> {
                "The storage limit for optimized versions is reached. The next one needs up to ${neededBytes.toGb()} GB."
            }

            files.fetchFreeSpace() < neededBytes + MIN_FREE_SPACE -> {
                "The disk is almost full. The next version needs up to ${neededBytes.toGb()} GB."
            }

            else -> {
                null
            }
        }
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
