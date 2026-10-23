package anystream.service.stats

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
 * Polls [ServerStatsService] on a 2-second cadence and republishes each
 * snapshot as a [Notification.ServerStatsUpdate]. Permission filtering is
 * handled by the notifications route's per-scope rules — this producer
 * always emits at Global scope.
 */
@SingleIn(ServerScope::class)
@Inject
class ServerStatsNotifier(
    private val serverStatsService: ServerStatsService,
    private val bus: NotificationBus,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch { run() }
    }

    private suspend fun run() {
        while (true) {
            runCatching { serverStatsService.snapshot() }
                .getOrNull()
                ?.let { bus.emit(Notification.ServerStatsUpdate(it)) }
            delay(POLL_INTERVAL.inWholeMilliseconds)
        }
    }

    private companion object {
        val POLL_INTERVAL = 2.seconds
    }
}
