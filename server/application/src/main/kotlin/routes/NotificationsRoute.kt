package anystream.routes

import anystream.data.UserSession
import anystream.di.ServerScope
import anystream.library.observability.FolderActivityNotifier
import anystream.library.observability.ItemProcessingTracker
import anystream.library.observability.NotificationBus
import anystream.library.observability.OperationEventsNotifier
import anystream.service.stats.ServerStatsNotifier
import anystream.service.stream.PlaybackSessionsNotifier
import anystream.models.Permission
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.models.api.NotificationScope
import anystream.util.extractUserSession
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.routing.Route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.send
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * `/api/ws/notifications` — single push channel for every kind of
 * client notification (activity rollups, media changes, server stats, logs,
 * playback session summaries).
 *
 * Permission filtering is per [Notification.scope]:
 *   - [NotificationScope.Global]: requires [Permission.ConfigureSystem].
 *   - [NotificationScope.Library]: requires either ConfigureSystem or
 *     library access (currently approximated by [Permission.ViewCollection]).
 *   - [NotificationScope.User]: matches the connection's `userId`.
 *
 * Frames on the wire are [NotificationBatch] envelopes flushed every
 * ~100ms so a burst of events ships as one parse on the client.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class NotificationsRoute(
    private val bus: NotificationBus,
    // Force eager instantiation of notification producers; Metro only
    // creates @SingleIn classes when something depends on them.
    @Suppress("unused") private val folderActivityNotifier: FolderActivityNotifier,
    @Suppress("unused") private val itemProcessingTracker: ItemProcessingTracker,
    @Suppress("unused") private val operationEventsNotifier: OperationEventsNotifier,
    @Suppress("unused") private val serverStatsNotifier: ServerStatsNotifier,
    @Suppress("unused") private val playbackSessionsNotifier: PlaybackSessionsNotifier,
) : RoutingController {
    private val json = Json { ignoreUnknownKeys = true }

    override fun init(parent: Route) {
        parent.webSocket("/ws/notifications") { wsNotifications() }
    }

    private suspend fun DefaultWebSocketServerSession.wsNotifications() {
        val session = checkNotNull(extractUserSession())
        val pending = ArrayDeque<Notification>()
        val mutex = Mutex()

        coroutineScope {
            val ingester = launch {
                bus.events.collect { notification ->
                    if (!session.canReceive(notification)) return@collect
                    mutex.withLock {
                        if (pending.size >= MAX_PENDING) pending.removeFirst()
                        pending.addLast(notification)
                    }
                }
            }

            val flusher = launch {
                while (isActive) {
                    delay(BATCH_FLUSH_MS)
                    val batch = mutex.withLock {
                        if (pending.isEmpty()) null
                        else NotificationBatch(pending.toList()).also { pending.clear() }
                    }
                    if (batch != null) {
                        send(json.encodeToString(NotificationBatch.serializer(), batch))
                    }
                }
            }

            try {
                for (frame in incoming) {
                    // No client-side requests today; the connection is
                    // receive-only after the auth token. Drop incoming
                    // frames silently so a future client revision can
                    // round-trip without breaking compatibility.
                    @Suppress("UNUSED_VARIABLE")
                    val ignored = frame
                }
            } catch (_: ClosedReceiveChannelException) {
                // peer closed; cancel pumps in finally
            } finally {
                ingester.cancel()
                flusher.cancel()
            }
        }
    }

    private fun UserSession.canReceive(notification: Notification): Boolean {
        return when (val scope = notification.scope) {
            is NotificationScope.Global -> Permission.check(Permission.ConfigureSystem, permissions)

            is NotificationScope.Library -> {
                Permission.check(Permission.ConfigureSystem, permissions) ||
                    Permission.check(Permission.ViewCollection, permissions)
            }

            is NotificationScope.User -> scope.userId == userId
        }
    }

    private companion object {
        const val BATCH_FLUSH_MS = 100L
        const val MAX_PENDING = 1024
    }
}
