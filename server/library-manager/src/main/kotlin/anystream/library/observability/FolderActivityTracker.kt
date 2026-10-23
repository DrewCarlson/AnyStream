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

import anystream.di.ServerScope
import anystream.library.jobs.FolderActivitySnapshot
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.models.DirectoryId
import anystream.models.LibraryId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@SingleIn(ServerScope::class)
@Inject
class FolderActivityTracker(
    private val jobQueue: JobQueue,
    private val jobDao: JobDao,
    scope: CoroutineScope,
) {
    private val updates = MutableSharedFlow<FolderActivitySnapshot>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events = updates.asSharedFlow()
    private val pending = mutableSetOf<Pair<LibraryId, DirectoryId>>()
    private val mutex = Mutex()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            jobQueue.events.collect { event ->
                val row = jobDao.get(event.jobId) ?: return@collect
                mutex.withLock { pending.add(row.libraryId to row.directoryId) }
                wakeup.trySend(Unit)
            }
        }
        scope.launch {
            for (signal in wakeup) {
                delay(500)
                val folders = mutex.withLock { pending.toList().also { pending.clear() } }
                for ((libraryId, directoryId) in folders) {
                    jobDao.folderActivity(libraryId, directoryId)?.let { updates.emit(it) }
                }
            }
        }
    }
}
