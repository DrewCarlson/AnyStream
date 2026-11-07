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
package anystream.library.observability

import anystream.commands.JobId
import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.workers.LifecyclePublisher
import anystream.models.MediaLinkId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory

/**
 * Pushes the current state of runs and files touched by job transitions,
 * coalesced so a busy scan sends each run and file at most once per window.
 */
@SingleIn(ServerScope::class)
@Inject
class LibraryActivityNotifier(
    dao: JobDao,
    lifecycle: LifecyclePublisher,
    libraryDao: LibraryDao,
    bus: NotificationBus,
    scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val runs = mutableSetOf<JobId>()
    private val files = mutableSetOf<MediaLinkId>()
    private val mutex = Mutex()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dao.activityChanges.collect { touched ->
                mutex.withLock {
                    runs += touched.runs
                    files += touched.files
                }
                wakeup.trySend(Unit)
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            lifecycle.events.collect { event ->
                mutex.withLock { files += event.mediaLinkId }
                wakeup.trySend(Unit)
            }
        }
        scope.launch {
            for (signal in wakeup) {
                delay(COALESCE_MS)
                val (runIds, fileIds) = mutex.withLock {
                    (runs.toList() to files.toList()).also {
                        runs.clear()
                        files.clear()
                    }
                }
                try {
                    runIds.forEach { id ->
                        dao.operationSummary(id)?.let { bus.emit(Notification.RunChanged(it.toView())) }
                    }
                    if (fileIds.isNotEmpty()) {
                        val libraryNames = libraryDao.fetchLibraries().associate { it.id to it.name }
                        fileIds.forEach { id ->
                            dao.findItemSummary(id)?.let { bus.emit(Notification.ItemStatusChanged(it.toView(libraryNames))) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("Failed to publish library activity; asking clients to resync", e)
                    bus.emit(Notification.ResyncRequired)
                }
            }
        }
    }

    private companion object {
        const val COALESCE_MS = 500L
    }
}
