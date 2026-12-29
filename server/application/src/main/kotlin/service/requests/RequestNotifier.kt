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
package anystream.service.requests

import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.MediaRequestRow
import anystream.models.UserId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val MIN_INTERVAL = 1.seconds
private const val BUFFERED_REQUESTS = 256

/** Tells the clients that requests have changed, at most once per second. They load what they show again then. */
@SingleIn(ServerScope::class)
@Inject
class RequestNotifier(
    private val bus: NotificationBus,
    scope: CoroutineScope,
) {
    private val waitingFlow = MutableSharedFlow<MediaRequestRow>(
        extraBufferCapacity = BUFFERED_REQUESTS,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Requests that somebody has to decide about from now on. */
    val waiting: SharedFlow<MediaRequestRow> = waitingFlow.asSharedFlow()

    private val changedUsers = mutableSetOf<UserId>()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            for (change in signal) {
                val users = synchronized(changedUsers) { changedUsers.toSet().also { changedUsers.clear() } }
                users.forEach { bus.emit(Notification.RequestsChanged(it)) }
                bus.emit(Notification.RequestsToReviewChanged)
                delay(MIN_INTERVAL)
            }
        }
    }

    fun tellChanged(userIds: Collection<UserId>) {
        if (userIds.isEmpty()) return
        synchronized(changedUsers) { changedUsers += userIds }
        signal.trySend(Unit)
    }

    fun tellChanged(userId: UserId) = tellChanged(listOf(userId))

    fun tellWaiting(request: MediaRequestRow) {
        waitingFlow.tryEmit(request)
        tellChanged(request.userId)
    }
}
