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
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.models.LibraryId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@SingleIn(ServerScope::class)
@Inject
class LibraryActivityNotifier(
    queue: JobQueue,
    dao: JobDao,
    bus: NotificationBus,
    scope: CoroutineScope,
) {
    private val pending = mutableSetOf<LibraryId>()
    private val mutex = Mutex()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            queue.events.collect { event ->
                (event.job ?: dao.get(event.jobId))?.let { row ->
                    mutex.withLock { pending.add(row.libraryId) }
                    wakeup.trySend(Unit)
                }
            }
        }
        scope.launch {
            for (signal in wakeup) {
                delay(500)
                val libraries = mutex.withLock { pending.toList().also { pending.clear() } }
                libraries.forEach { bus.emit(Notification.LibraryActivityChanged(it)) }
            }
        }
    }
}
