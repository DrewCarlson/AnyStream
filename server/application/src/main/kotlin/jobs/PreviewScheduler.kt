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
import anystream.models.api.PreviewActivityView
import anystream.models.filename
import anystream.service.stream.fileVersion
import anystream.service.stream.preview.PreviewException
import anystream.service.stream.preview.PreviewGenerator
import anystream.service.stream.preview.PreviewInterruptedException
import anystream.service.stream.scannedVersion
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration.Companion.minutes

private val CHECK_INTERVAL = 15.minutes

/** Creates the missing pictures for seeking one video after the other, as that reads the whole file. */
@SingleIn(ServerScope::class)
@Inject
class PreviewScheduler(
    private val generator: PreviewGenerator,
    private val store: PreviewStore,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val settings: SettingsDao,
    private val work: BackgroundWork,
    private val lifecycle: LifecyclePublisher,
    private val activity: PreviewActivityTracker,
    private val scanner: MediaFileScanner,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)

    /** What users asked for, in this order. */
    private val requests = LinkedHashSet<MediaLinkId>()

    /** Not deleted at once, as their pictures can be written at the moment. */
    private val removed = ConcurrentLinkedQueue<MediaLinkId>()

    /** Tried again after a restart, others would never get their turn when ffmpeg always runs out of memory. */
    private val interrupted = mutableMapOf<MediaLinkId, String>()

    /** Create the pictures of [id] before all others, also when that failed before or is turned off. */
    fun request(id: MediaLinkId) {
        synchronized(requests) { requests.add(id) }
        wakeUps.trySend(Unit)
    }

    /** Deletes the pictures of all videos, after those that are created at the moment. They are created again unless that is turned off. */
    fun deleteAll() {
        removed.addAll(store.findIds())
        wakeUps.trySend(Unit)
    }

    suspend fun run() {
        coroutineScope {
            launch {
                lifecycle.events.filterIsInstance<LifecycleEvent.Enriched>().collect { wakeUps.trySend(Unit) }
            }
            launch {
                scanner.removedLinks.collect { id ->
                    removed.add(id)
                    wakeUps.trySend(Unit)
                }
            }
            var isStarting = true
            while (true) {
                try {
                    if (isStarting) {
                        isStarting = false
                        findRemoved()
                    }
                    processVideos()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Failed to create pictures for seeking", e)
                }
                withTimeoutOrNull(CHECK_INTERVAL) { wakeUps.receive() }
            }
        }
    }

    /** Returns early when there is something new, which comes first. */
    private suspend fun processVideos() {
        deleteRemoved()
        if (!generator.isAvailable()) return
        processRequests()
        for (video in mediaLinkDao.findAnalyzedVideos()) {
            currentCoroutineContext().ensureActive()
            // The disk is only read for the others, which would take long for a whole library.
            if (video.scannedVersion?.let { store.isProcessed(video.id, it) } == true) continue
            val version = video.readVersion() ?: continue
            if (interrupted[video.id] == version) continue
            if (store.isProcessed(video.id, version)) continue
            val isEnabled = work.run {
                settings.getBoolean("previews.enabled", default = true).also { if (it) generate(video, version) }
            }
            if (!isEnabled) return
            if (!wakeUps.isEmpty) return
        }
    }

    /** Find videos that were removed without deleting their pictures, as the server stopped in between. */
    private suspend fun findRemoved() {
        store.findIds().chunked(500).forEach { ids ->
            removed.addAll(ids - mediaLinkDao.findByIds(ids).map { it.id }.toSet())
        }
    }

    private fun deleteRemoved() {
        while (true) {
            val id = removed.poll() ?: return
            runCatching { store.delete(id) }
                .onFailure { logger.warn("Failed to delete the pictures for seeking of {}", id, it) }
        }
    }

    private suspend fun processRequests() {
        while (true) {
            val id = synchronized(requests) { requests.firstOrNull() } ?: return
            try {
                val video = mediaLinkDao
                    .findById(id)
                    ?.takeIf { it.type == MediaLinkType.LOCAL && it.descriptor == Descriptor.VIDEO }
                val version = video?.readVersion()
                if (version != null && !store.hasPreviews(id, version)) {
                    work.run { generate(video, version) }
                }
            } finally {
                synchronized(requests) { requests.remove(id) }
            }
        }
    }

    private suspend fun generate(
        video: MediaLink,
        version: String,
    ) {
        val library = libraryDao.fetchLibraryForDirectory(video.directoryId) ?: return
        val view = PreviewActivityView(video.id, library.id, library.name, video.filename, System.currentTimeMillis())
        activity.track(view) {
            val isSuccessful = try {
                generator.generate(video.path(), store.prepare(video.id))
                true
            } catch (e: PreviewException) {
                logger.warn("No pictures for seeking in {}: {}", video.filePath, e.message)
                false
            } catch (e: PreviewInterruptedException) {
                logger.warn("No pictures for seeking in {} until the next start: {}", video.filePath, e.message)
                interrupted[video.id] = version
                return@track
            }
            // A file that is still copied or on a disconnected disk gets another chance.
            if (video.readVersion() == version) store.finish(video.id, version, isSuccessful)
        }
    }

    private fun MediaLink.path(): Path = fs.getPath(checkNotNull(filePath))

    private fun MediaLink.readVersion(): String? =
        try {
            path().fileVersion()
        } catch (_: IOException) {
            null
        }
}
