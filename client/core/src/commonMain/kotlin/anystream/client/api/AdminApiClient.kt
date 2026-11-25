package anystream.client.api

import anystream.models.api.Notification
import anystream.models.api.PlaybackSessions
import anystream.models.api.PlaybackStats
import anystream.models.api.ServerStats
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class AdminApiClient(
    private val core: AnyStreamApiCore,
    private val notifications: NotificationsClient,
) {
    val playbackSessions: StateFlow<PlaybackSessions> by lazy {
        notifications.notifications
            .filterIsInstance<Notification.PlaybackSessionsUpdate>()
            .map { it.sessions }
            .stateIn(core.scope, SharingStarted.WhileSubscribed(), PlaybackSessions())
    }

    val serverStats: StateFlow<ServerStats> by lazy {
        notifications.notifications
            .filterIsInstance<Notification.ServerStatsUpdate>()
            .map { it.stats }
            .stateIn(core.scope, SharingStarted.WhileSubscribed(), ServerStats())
    }

    suspend fun getServerStats(): ServerStats {
        return core.http.get("/api/admin/stats").body()
    }

    /** What all users played in the last [days]. */
    suspend fun getPlaybackStats(days: Int): PlaybackStats {
        return core.http.get("/api/admin/playback-stats") { parameter("days", days) }.bodyOrThrow()
    }

    /** Server log lines as a stream of [Notification.ServerLog] payloads. */
    val logs: Flow<Notification.ServerLog>
        get() = notifications.notifications.filterIsInstance<Notification.ServerLog>()
}
