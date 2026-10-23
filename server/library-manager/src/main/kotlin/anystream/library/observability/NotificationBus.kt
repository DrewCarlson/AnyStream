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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Single fan-out point for [Notification]s pushed over the
 * `/api/ws/notifications` endpoint. Producers (folder activity tracker,
 * playback sessions, server stats poller, etc.) emit into this bus; the
 * route filters per connection by [Notification.scope] before sending.
 *
 * Bounded buffer with [BufferOverflow.DROP_OLDEST]: flooded subscribers
 * miss the oldest events first rather than back-pressure producers.
 */
@SingleIn(ServerScope::class)
@Inject
class NotificationBus {
    private val _events = MutableSharedFlow<Notification>(
        extraBufferCapacity = BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<Notification> = _events.asSharedFlow()

    suspend fun emit(notification: Notification) {
        _events.emit(notification)
    }

    fun tryEmit(notification: Notification): Boolean = _events.tryEmit(notification)

    private companion object {
        const val BUFFER = 256
    }
}
