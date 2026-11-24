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
package anystream.routes

import anystream.data.UserSession
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.TargetKind
import anystream.library.observability.ItemProcessingTracker
import anystream.library.observability.LibraryActivityNotifier
import anystream.library.observability.NotificationBus
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.models.api.NotificationScope
import anystream.service.stats.ServerLogNotifier
import anystream.service.stats.ServerStatsNotifier
import anystream.service.stream.PlaybackSessionsNotifier
import anystream.util.findAccess
import anystream.util.withUserSession
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.routing.Route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.send
import kotlinx.coroutines.CoroutineStart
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
 *   - [NotificationScope.Library]: requires [Permission.ViewCollection] and
 *     access to the library at that moment, see [ContentAccess].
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
    private val jobDao: JobDao,
    private val userAccessDao: UserAccessDao,
    @Suppress("unused") private val serverLogNotifier: ServerLogNotifier,
    // Force eager instantiation of notification producers; Metro only
    // creates @SingleIn classes when something depends on them.
    @Suppress("unused") private val libraryActivityNotifier: LibraryActivityNotifier,
    @Suppress("unused") private val itemProcessingTracker: ItemProcessingTracker,
    @Suppress("unused") private val serverStatsNotifier: ServerStatsNotifier,
    @Suppress("unused") private val playbackSessionsNotifier: PlaybackSessionsNotifier,
) : RoutingController {
    override fun init(parent: Route) {
        parent.webSocket("/ws/notifications") {
            serveNotifications(bus, userAccessDao::findAccess) {
                jobDao
                    .runningJobs()
                    .filter { it.targetKind == TargetKind.METADATA }
                    .map { MetadataId(it.targetId) }
                    .distinct()
            }
        }
    }
}

internal suspend fun DefaultWebSocketServerSession.serveNotifications(
    bus: NotificationBus,
    findAccess: suspend (UserSession) -> ContentAccess,
    processingItems: suspend () -> List<MetadataId>,
) = withUserSession { session ->
    val json = Json { ignoreUnknownKeys = true }
    val pending = NotificationBatchBuffer()
    val mutex = Mutex()

    coroutineScope {
        val ingester = launch(start = CoroutineStart.UNDISPATCHED) {
            bus.events.collect { notification ->
                if (notification != Notification.ResyncRequired && !session.canReceive(notification.scope, findAccess)) return@collect
                mutex.withLock {
                    pending.add(notification)
                }
            }
        }

        // Subscribe before taking the snapshot so concurrent changes remain queued.
        val processing = if (Permission.check(Permission.ConfigureSystem, session.permissions)) processingItems() else emptyList()
        send(
            json.encodeToString(
                NotificationBatch.serializer(),
                NotificationBatch(
                    listOf(
                        Notification.SessionReady(session.userId, processing),
                    ),
                ),
            ),
        )
        val flusher = launch {
            while (isActive) {
                delay(BATCH_FLUSH_MS)
                val batch = mutex.withLock {
                    pending.drain()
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

internal suspend fun UserSession.canReceive(
    scope: NotificationScope,
    findAccess: suspend (UserSession) -> ContentAccess,
): Boolean {
    return when (scope) {
        is NotificationScope.Global -> {
            Permission.check(Permission.ConfigureSystem, permissions)
        }

        is NotificationScope.Library -> {
            Permission.check(Permission.ConfigureSystem, permissions) ||
                (Permission.check(Permission.ViewCollection, permissions) && findAccess(this).allowsLibrary(scope.libraryId))
        }

        is NotificationScope.User -> {
            scope.userId == userId
        }
    }
}

private const val BATCH_FLUSH_MS = 100L
private const val MAX_PENDING = 1024

/** Access requires the connection mutex. */
internal class NotificationBatchBuffer(
    private val capacity: Int = MAX_PENDING,
) {
    private val pending = ArrayDeque<Notification>()

    init {
        require(capacity > 0)
    }

    private var overflowed = false

    fun add(notification: Notification) {
        if (pending.size == capacity) {
            pending.removeFirst()
            overflowed = true
        }
        pending.addLast(notification)
    }

    fun drain(): NotificationBatch? =
        if (pending.isEmpty()) {
            null
        } else {
            val dropped = if (overflowed) listOf(Notification.ResyncRequired) else emptyList()
            NotificationBatch(dropped + pending).also {
                pending.clear()
                overflowed = false
            }
        }
}
