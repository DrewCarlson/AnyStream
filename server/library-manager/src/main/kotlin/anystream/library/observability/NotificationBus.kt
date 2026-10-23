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

    private companion object {
        const val BUFFER = 256
    }
}
