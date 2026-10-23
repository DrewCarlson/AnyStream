package anystream.service.stream

import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * Polls [StreamService.getPlaybackSessions] on a 2-second cadence and
 * republishes each distinct snapshot as a
 * [Notification.PlaybackSessionsUpdate]. Drives the admin "active streams"
 * panel.
 */
@SingleIn(ServerScope::class)
@Inject
class PlaybackSessionsNotifier(
    private val streamService: StreamService,
    private val bus: NotificationBus,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch { run() }
    }

    private suspend fun run() {
        var last: anystream.models.api.PlaybackSessions? = null
        while (true) {
            val current = runCatching { streamService.getPlaybackSessions() }.getOrNull()
            if (current != null && current != last) {
                bus.emit(Notification.PlaybackSessionsUpdate(current))
                last = current
            }
            delay(POLL_INTERVAL.inWholeMilliseconds)
        }
    }

    private companion object {
        val POLL_INTERVAL = 2.seconds
    }
}
