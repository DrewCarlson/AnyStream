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

import anystream.db.DownloadConversionDao
import anystream.db.DownloadConversionOrder
import anystream.db.PreparedVersionDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.media.scanner.MediaFileScanner
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.VideoQuality
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.DownloadConversion
import anystream.models.api.DownloadConversion.State
import anystream.service.stream.OriginalFile
import anystream.service.stream.downloads.DownloadConversionFiles
import anystream.service.stream.downloads.DownloadRemuxer
import anystream.service.stream.fileVersion
import anystream.service.stream.prepared.Conversion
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.copyTo
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.moveTo
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val BYTES_PER_GB = 1_000_000_000L

/** What is left on the disk for everything else. */
private const val MIN_FREE_SPACE = 2 * BYTES_PER_GB

/** One user must not keep the server busy for weeks. */
private const val MAX_QUEUED_ORDERS = 50

/** The device orders the file again when it comes back later. */
private val MAX_UNUSED_TIME = 7.days

/** How often files that can't be read at the moment are tried again, and unused ones are searched. */
private val CHECK_INTERVAL = 5.minutes

/**
 * Converts files for devices that can't play the original, or that want a smaller one, one after the other while nobody
 * watches something that is converted. The queue is in the database, so it continues after a restart.
 */
@SingleIn(ServerScope::class)
@Inject
class DownloadConversions(
    private val dao: DownloadConversionDao,
    private val encoder: PreparedVersionEncoder,
    private val remuxer: DownloadRemuxer,
    private val files: DownloadConversionFiles,
    private val preparedDao: PreparedVersionDao,
    private val preparedFiles: PreparedVersionFiles,
    private val settings: SettingsDao,
    private val work: BackgroundWork,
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

        /** Why it has to wait, null while it is converted. */
        @Volatile
        var obstacle: String? = null

        /** Whether it succeeded, null as long as it is converted. */
        @Volatile
        var result: Boolean? = null
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)
    private val cleanUps = Channel<Unit>(Channel.CONFLATED)

    /** A finished file must not be deleted before the database knows it. */
    private val filesLock = Mutex()

    @Volatile
    private var current: Current? = null

    /** The file that is read at the moment, null while it waits. */
    val convertedFile: MediaLinkId? get() = current?.takeIf { it.obstacle == null }?.mediaLinkId

    /** The orders that can only be converted once other files are gone. */
    private val lackingSpace: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private val meter = WorkMeter()
    private val meterLock = Mutex()

    /** The orders up to this one had their turn, null when nothing can be converted. */
    @Volatile
    private var lastId: Int? = null

    val state: StateFlow<BackgroundState> get() = meter.state

    /** How often to look whether something may be converted. */
    internal var pollInterval = 5.seconds

    /**
     * Asking again for the same [orderId], file and [quality] continues with the first order, unless that failed or its file is gone.
     * Null when too many orders of the user are waiting.
     */
    suspend fun order(
        userId: UserId,
        orderId: String,
        mediaLinkId: MediaLinkId,
        fileVersion: String,
        quality: VideoQuality,
    ): DownloadConversionOrder? {
        val existing = find(userId, orderId)
        val isUsable = existing?.mediaLinkId == mediaLinkId &&
            existing.fileVersion == fileVersion &&
            existing.quality == quality &&
            existing.problem == null &&
            (existing.sizeBytes == null || files.open(existing.id) != null)
        if (isUsable) return existing
        if (dao.countQueued(userId) >= MAX_QUEUED_ORDERS) return null
        return dao.insert(userId, orderId, mediaLinkId, fileVersion, quality).also {
            wakeUps.trySend(Unit)
            cleanUps.trySend(Unit)
            updateState()
        }
    }

    suspend fun find(
        userId: UserId,
        orderId: String,
    ): DownloadConversionOrder? = dao.find(userId, orderId)?.also { dao.markUsed(it.id) }

    fun describe(order: DownloadConversionOrder): DownloadConversion {
        val running = current?.takeIf { it.id == order.id }
        return when {
            order.problem != null -> DownloadConversion(State.FAILED, problem = order.problem)
            order.sizeBytes != null -> DownloadConversion(State.READY, progress = 1f, size = order.sizeBytes)
            running != null -> DownloadConversion(State.RUNNING, progress = running.progress, problem = running.obstacle)
            else -> DownloadConversion(State.QUEUED, problem = "Waiting for free space on the server".takeIf { order.id in lackingSpace })
        }
    }

    /** Also stops converting it. False when there is no such order. */
    suspend fun delete(
        userId: UserId,
        orderId: String,
    ): Boolean =
        dao.delete(userId, orderId).also {
            cleanUps.trySend(Unit)
            updateState()
        }

    /** Look again whether there is enough space. */
    fun wakeUp() {
        wakeUps.trySend(Unit)
    }

    private suspend fun updateState(
        result: Boolean? = null,
        file: MediaLinkId? = null,
    ) = meterLock.withLock {
        val running = current
        // Also while it looks whether there is enough by now.
        val isWaitingForSpace = lackingSpace.isNotEmpty() && (running == null || running.id in lackingSpace)
        val shown = running?.takeIf { it.obstacle == null && !isWaitingForSpace }
        meter.update(
            left = (lastId?.let { dao.findQueuedIds(it) }.orEmpty() + lackingSpace).size,
            current = listOfNotNull(shown?.fileName),
            currentFiles = listOfNotNull(shown?.mediaLinkId),
            waiting = when {
                isWaitingForSpace -> ActivityWaitingReason.DISK_FULL
                running?.obstacle != null -> ActivityWaitingReason.TRANSCODING
                else -> null
            },
            result = result,
            file = file,
        )
    }

    /** Deletes all files that wait for their device, which orders them again when it still wants them. */
    suspend fun deleteReady() {
        dao.deleteReady()
        cleanUps.trySend(Unit)
    }

    /** The converted file of the order [id], null when it is gone or belongs to somebody else. */
    suspend fun findFile(
        id: Int,
        userId: UserId,
        mediaLinkId: MediaLinkId,
    ): OriginalFile? {
        val order = dao.find(id)?.takeIf { it.userId == userId && it.mediaLinkId == mediaLinkId && it.sizeBytes != null } ?: return null
        dao.markUsed(id)
        return files.open(order.id)
    }

    suspend fun run() {
        ignoreFailure { files.deleteWork() }
        coroutineScope {
            launch { scanner.removedLinks.collect { cleanUps.trySend(Unit) } }
            launch {
                while (true) {
                    logFailures("Failed to remove old converted downloads") { cleanUp() }
                    withTimeoutOrNull(CHECK_INTERVAL) { cleanUps.receive() }
                }
            }
            var position = 0
            while (true) {
                var next: Pair<DownloadConversionOrder, String>? = null
                logFailures("Failed to convert downloads") {
                    next = dao.findNext(position)?.takeIf { encoder.isAvailable() }
                    lastId = position.takeIf { next != null }
                    updateState()
                    next?.let { (order, path) -> convert(order, fs.getPath(path)) }
                }
                // Those that can't be read or lack space at the moment stay in the queue and don't keep the others from their turn.
                position = next?.first?.id ?: 0
                if (next == null) withTimeoutOrNull(CHECK_INTERVAL) { wakeUps.receive() }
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

    private suspend fun convert(
        order: DownloadConversionOrder,
        file: Path,
    ) {
        val finished = coroutineScope {
            val job = launch(start = CoroutineStart.LAZY) {
                updateState()
                // It can have been deleted before it could be cancelled.
                if (dao.find(order.id) != null) prepare(order, file)
            }
            val started = Current(order.id, order.mediaLinkId, fileNameOf("$file"), job)
            current = started
            try {
                job.join()
            } finally {
                current = null
                work.isConvertingDownload = false
            }
            started
        }
        updateState(finished.result, finished.mediaLinkId)
    }

    private suspend fun prepare(
        order: DownloadConversionOrder,
        file: Path,
    ) {
        // A disconnected disk can come back.
        val fileVersion = file.readVersion() ?: return
        if (fileVersion != order.fileVersion) return markFailed(order.id, "The original file was replaced")
        try {
            val conversion = encoder.plan(file, order.quality)
            val prepared = conversion?.let { findPrepared(order, it.maxBytes) }
            val neededBytes = prepared?.fileSize() ?: conversion?.maxBytes ?: file.fileSize()
            if (!awaitTurn(order.id, neededBytes)) return
            work.isConvertingDownload = true
            logger.info("Converting {} for a download in {}", file, order.quality.label)
            val target = files.prepareWork().resolve("${order.id}.mp4")
            when {
                conversion == null -> remuxer.remux(file, target) { current?.progress = it }
                prepared != null -> prepared.copyTo(target)
                else -> encode(conversion, target)
            }
            if (file.readVersion() == fileVersion) finish(order.id, target)
        } catch (e: PreparedVersionException) {
            logger.warn("Failed to convert {}: {}", file, e.message)
            // A file on a disk that was disconnected gets another chance.
            if (file.readVersion() == fileVersion) markFailed(order.id, e.message.orEmpty().withoutFolders(file))
        } catch (e: IOException) {
            logger.warn("Failed to convert {}, trying again later: {}", file, e.message)
        } finally {
            ignoreFailure { files.deleteWork() }
        }
    }

    private suspend fun markFailed(
        id: Int,
        problem: String,
    ) {
        dao.markFailed(id, problem)
        current?.result = false
        lackingSpace -= id
    }

    /** A version that was converted in advance in this quality or a better one, and isn't larger than the download may be. */
    private suspend fun findPrepared(
        order: DownloadConversionOrder,
        maxBytes: Long,
    ): Path? =
        preparedDao
            .findReady(order.mediaLinkId, order.fileVersion)
            .filterValues { it.height == order.quality.height && it.bitrate >= order.quality.bitrate }
            .keys
            .map(preparedFiles::find)
            .find { it.exists() && it.fileSize() <= maxBytes }

    private suspend fun encode(
        conversion: Conversion,
        target: Path,
    ) = coroutineScope {
        val isPaused = MutableStateFlow(false)
        val pausing = launch {
            while (true) {
                delay(pollInterval)
                val obstacle = findObstacle()
                isPaused.value = obstacle != null
                setObstacle(obstacle)
            }
        }
        encoder.convert(conversion, target, isPaused) { current?.progress = it }
        pausing.cancel()
    }

    private suspend fun setObstacle(obstacle: String?) {
        val running = current ?: return
        val isChanged = running.obstacle != obstacle
        running.obstacle = obstacle
        if (isChanged) updateState()
    }

    private suspend fun finish(
        id: Int,
        converted: Path,
    ) {
        val isWanted = filesLock.withLock {
            val target = files.find(id)
            val size = converted.fileSize()
            converted.moveTo(target, REPLACE_EXISTING)
            dao.markReady(id, size).also { if (!it) target.deleteIfExists() }
        }
        if (isWanted) current?.result = true
    }

    /** ffmpeg names the files with their whole path, which isn't for every user. */
    private fun String.withoutFolders(file: Path): String =
        listOfNotNull(file.parent, files.workDirectory).fold(this) { text, folder -> text.replace("$folder${fs.separator}", "") }

    /** Waits for the processor. False when there isn't enough space at the moment. */
    private suspend fun awaitTurn(
        id: Int,
        neededBytes: Long,
    ): Boolean {
        val maxBytes = fetchMaxBytes()
        if (maxBytes != null && neededBytes > maxBytes) {
            throw PreparedVersionException("This download needs up to ${neededBytes.toGb()} GB, over the server's limit")
        }
        while (true) {
            val obstacle = findObstacle()
            setObstacle(obstacle)
            if (obstacle == null) break
            delay(pollInterval)
        }
        val hasSpace = hasSpace(neededBytes, maxBytes)
        if (!hasSpace) {
            lackingSpace += id
        } else if (lackingSpace.remove(id)) {
            updateState()
        }
        return hasSpace
    }

    private fun findObstacle(): String? = if (work.isProcessorNeeded) "Waiting for a stream to finish transcoding" else null

    private suspend fun hasSpace(
        neededBytes: Long,
        maxBytes: Long?,
    ): Boolean =
        (maxBytes == null || dao.fetchUsedBytes() + neededBytes <= maxBytes) &&
            files.fetchFreeSpace() >= neededBytes + MIN_FREE_SPACE

    /** Null without a limit. */
    private suspend fun fetchMaxBytes(): Long? =
        settings.get(ServerSettings.DownloadStorage).takeIf { it > 0 }?.let { (it * BYTES_PER_GB).toLong() }

    private fun Long.toGb(): Long = (this + BYTES_PER_GB - 1) / BYTES_PER_GB

    /** Forget orders that nobody asks for anymore, and remove files without an order, also while they are converted. */
    private suspend fun cleanUp() =
        filesLock.withLock {
            dao.deleteUnused(Clock.System.now() - MAX_UNUSED_TIME)
            current?.let { if (dao.find(it.id) == null) it.job.cancel() }
            val existing = files.findAll()
            val ready = dao.findReadyIds()
            // The device orders it again.
            (ready - existing.keys).forEach { dao.delete(it) }
            (existing - ready).values.forEach { file ->
                // Tried again later, a file that is still sent can't be deleted everywhere.
                runCatching { file.deleteIfExists() }.onFailure { logger.warn("Failed to delete {}", file, it) }
            }
            // Also those whose original is missing, until it is back.
            lackingSpace -= lackingSpace.toSet() - dao.findQueuedIds()
            if (lackingSpace.isNotEmpty()) wakeUps.trySend(Unit) else updateState()
        }

    private fun Path.readVersion(): String? =
        try {
            fileVersion()
        } catch (_: IOException) {
            null
        }
}
