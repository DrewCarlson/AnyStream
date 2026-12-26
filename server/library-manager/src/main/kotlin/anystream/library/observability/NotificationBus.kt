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
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription

/**
 * Single fan-out point for [Notification]s pushed over the
 * `/api/ws/notifications` endpoint. Producers (folder activity tracker,
 * playback sessions, server stats poller, etc.) emit into this bus; the
 * route filters per connection by [Notification.scope] before sending.
 *
 * Bounded buffer with [BufferOverflow.DROP_OLDEST]: flooded subscribers
 * miss the oldest events first rather than back-pressure producers, and
 * receive [Notification.ResyncRequired] in place of what they missed.
 */
@SingleIn(ServerScope::class)
@Inject
class NotificationBus {
    private class Sequenced(
        val seq: Long,
        val notification: Notification,
    )

    private val _events = MutableSharedFlow<Sequenced>(
        extraBufferCapacity = BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private var nextSeq = 0L

    val events: Flow<Notification> = flow {
        var last = Long.MAX_VALUE
        _events
            .onSubscription { last = synchronized(this@NotificationBus) { nextSeq - 1 } }
            .collect { event ->
                if (event.seq > last + 1) emit(Notification.ResyncRequired)
                last = maxOf(last, event.seq)
                emit(event.notification)
            }
    }

    /** Whether anybody listens, what takes long to find out isn't needed otherwise. */
    val hasListeners: Boolean get() = _events.subscriptionCount.value > 0

    suspend fun emit(notification: Notification) {
        tryEmit(notification)
    }

    // DROP_OLDEST never rejects; the lock keeps sequence numbers in buffer order.
    fun tryEmit(notification: Notification): Boolean = synchronized(this) { _events.tryEmit(Sequenced(nextSeq++, notification)) }

    private companion object {
        const val BUFFER = 256
    }
}
