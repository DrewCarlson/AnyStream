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

import anystream.commands.LifecycleEvent
import anystream.db.BackgroundFailureDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.library.workers.LifecyclePublisher
import anystream.media.scanner.MediaFileScanner
import anystream.models.Descriptor
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.PreviewActivityView
import anystream.models.filename
import anystream.service.stream.fileVersion
import anystream.service.stream.preview.PreviewException
import anystream.service.stream.preview.PreviewGenerator
import anystream.service.stream.preview.PreviewInterruptedException
import anystream.service.stream.scannedVersion
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/** Creates the missing pictures for seeking, the newest videos first and as many at the same time as [BackgroundWork] allows. */
@SingleIn(ServerScope::class)
@Inject
class PreviewScheduler(
    private val generator: PreviewGenerator,
    private val store: PreviewStore,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val failures: BackgroundFailureDao,
    private val settings: SettingsDao,
    private val work: BackgroundWork,
    private val lifecycle: LifecyclePublisher,
    private val activity: PreviewActivityTracker,
    private val scanner: MediaFileScanner,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    private val queue = BackgroundQueue(
        name = "create pictures for seeking",
        idOf = MediaLink::id,
        findAll = { if (generator.isAvailable()) mediaLinkDao.findAnalyzedVideos() else emptyList() },
        isEnabled = { settings.get(ServerSettings.CreatePreviews) },
        isPending = ::isPending,
        findObstacle = {
            when {
                work.isPaused() -> ActivityWaitingReason.PAUSED
                store.isFull() -> ActivityWaitingReason.DISK_FULL
                else -> null
            }
        },
    )

    val state: StateFlow<BackgroundState> get() = queue.state

    internal var minListInterval by queue::minListInterval

    /** What users asked for, in this order. */
    private val requests = LinkedHashSet<MediaLinkId>()

    /** Not deleted at once, as their pictures can be written at the moment. */
    private val removed = ConcurrentLinkedQueue<MediaLinkId>()

    /** Tried again after a restart, others would never get their turn when ffmpeg always runs out of memory. */
    private val interrupted = ConcurrentHashMap<MediaLinkId, String>()

    /** Create the pictures of [id] before all others, also when that failed before or is turned off. */
    fun request(id: MediaLinkId) {
        synchronized(requests) { requests.add(id) }
        queue.wakeUp()
    }

    /** Look again whether something can be done. */
    fun wakeUp() = queue.wakeUp()

    /** Creates the pictures of the videos [ids], which failed before, once more. */
    fun retry(ids: Collection<MediaLinkId>) {
        ids.forEach { id ->
            interrupted.remove(id)
            store.forget(id)
        }
        queue.wakeUp()
    }

    /** Deletes the pictures of all videos, after those that are created at the moment. They are created again unless that is turned off. */
    fun deleteAll() {
        removed.addAll(store.findIds())
        queue.wakeUp()
    }

    suspend fun run() {
        coroutineScope {
            launch {
                lifecycle.events.filterIsInstance<LifecycleEvent.Enriched>().collect { queue.wakeUp() }
            }
            launch {
                scanner.removedLinks.collect { id ->
                    removed.add(id)
                    queue.wakeUp()
                }
            }
            launch { work.pauseState.drop(1).collect { queue.onObstacleChanged() } }
            try {
                findRemoved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Failed to find pictures for seeking of removed videos", e)
            }
            queue.run(work.maxFiles) {
                // Also when the next video has to wait for players.
                queue.whileChoosing { deleteRemoved() }
                work.run { queue.processNext(::findRequested, ::processVideo) }
            }
        }
    }

    private suspend fun processVideo(video: MediaLink) {
        try {
            video.readVersion()?.let { version -> queue.reading(video.filename, video.id) { generate(video, version) } }
        } finally {
            synchronized(requests) { requests.remove(video.id) }
        }
    }

    private fun isPending(video: MediaLink): Boolean {
        // The disk is only read for the others, which would take long for a whole library.
        if (video.scannedVersion?.let { store.isProcessed(video.id, it) } == true) return false
        val version = video.readVersion() ?: return false
        return interrupted[video.id] != version && !store.isProcessed(video.id, version)
    }

    private suspend fun findRequested(): MediaLink? {
        deleteRemoved()
        while (true) {
            val id = synchronized(requests) { requests.firstOrNull { !queue.isActive(it) } } ?: return null
            if (!generator.isAvailable()) return null
            val video = mediaLinkDao
                .findById(id)
                ?.takeIf { it.type == MediaLinkType.LOCAL && it.descriptor == Descriptor.VIDEO }
            val version = video?.readVersion()
            if (version != null && !store.hasPreviews(id, version)) return video
            synchronized(requests) { requests.remove(id) }
        }
    }

    /** Find videos that were removed without deleting their pictures, as the server stopped in between. */
    private suspend fun findRemoved() {
        store.findIds().chunked(500).forEach { ids ->
            removed.addAll(ids - mediaLinkDao.findByIds(ids).map { it.id }.toSet())
        }
    }

    private fun deleteRemoved() {
        val ids = generateSequence { removed.poll() }.toSet()
        for (id in ids) {
            if (queue.isActive(id)) {
                removed.add(id)
                continue
            }
            runCatching { store.delete(id) }
                .onFailure { logger.warn("Failed to delete the pictures for seeking of {}", id, it) }
        }
    }

    private suspend fun generate(
        video: MediaLink,
        version: String,
    ) {
        val library = libraryDao.fetchLibraryForDirectory(video.directoryId) ?: return
        val view = PreviewActivityView(video.id, library.id, library.name, video.filename, System.currentTimeMillis())
        activity.track(view) {
            try {
                generator.generate(video.path(), store.prepare(video.id))
                // A file that is still copied or on a disconnected disk gets another chance.
                if (video.readVersion() == version) {
                    store.finish(video.id, version, isSuccessful = true)
                    failures.delete(ActivityKind.PREVIEWS, listOf(video.id))
                    queue.count(video.id, isSuccessful = true, video.id)
                }
            } catch (e: PreviewException) {
                logger.warn("No pictures for seeking in {}: {}", video.filePath, e.message)
                if (video.readVersion() == version) {
                    store.finish(video.id, version, isSuccessful = false)
                    saveFailure(video, version, e)
                }
            } catch (e: PreviewInterruptedException) {
                logger.warn("No pictures for seeking in {} until the next start: {}", video.filePath, e.message)
                interrupted[video.id] = version
                saveFailure(video, version, e)
            } catch (e: IOException) {
                // A full disk is no problem of the video.
                if (!store.isFull() && video.readVersion() == version) saveFailure(video, version, e)
                throw e
            }
        }
    }

    private suspend fun saveFailure(
        video: MediaLink,
        version: String,
        problem: Exception,
    ) {
        val isNew = failures.save(ActivityKind.PREVIEWS, video.id, version, problem.message)
        if (isNew) queue.count(video.id, isSuccessful = false, video.id)
    }

    private fun MediaLink.path(): Path = fs.getPath(checkNotNull(filePath))

    private fun MediaLink.readVersion(): String? =
        try {
            path().fileVersion()
        } catch (_: IOException) {
            null
        }
}
