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
package anystream.client.api

import anystream.models.PlaybackSessionId
import anystream.models.api.BackupsResponse
import anystream.models.api.CreateWebhookResponse
import anystream.models.api.DatabaseBackup
import anystream.models.api.HardwareStatus
import anystream.models.api.HealthCheck
import anystream.models.api.Notification
import anystream.models.api.PlaybackSessions
import anystream.models.api.PlaybackStats
import anystream.models.api.PluginBody
import anystream.models.api.PluginInfo
import anystream.models.api.PluginsResponse
import anystream.models.api.ServerLogEntry
import anystream.models.api.ServerStats
import anystream.models.api.ServerTask
import anystream.models.api.SessionCommand
import anystream.models.api.SessionGraph
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookInfo
import anystream.models.api.WebhookResult
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

private const val BACKUPS = "/api/admin/backups"
private const val BACKUP_PART_BYTES = 64 * 1024
private const val HARDWARE = "/api/admin/hardware"
private const val PLUGINS = "/api/admin/plugins"
private const val WEBHOOKS = "/api/admin/webhooks"

class AdminApiClient(
    private val core: AnyStreamApiCore,
    private val notifications: NotificationsClient,
) {
    val serverStats: StateFlow<ServerStats> by lazy {
        notifications.notifications
            .filterIsInstance<Notification.ServerStatsUpdate>()
            .map { it.stats }
            .stateIn(core.scope, SharingStarted.WhileSubscribed(), ServerStats())
    }

    /** What is played right now, [Notification.PlaybackSessionsUpdate] only tells the changes. */
    suspend fun getPlaybackSessions(): PlaybackSessions = core.http.get("/api/admin/playback-sessions").bodyOrThrow()

    /** What a stream needed in the last ten minutes. */
    suspend fun getSessionGraph(id: PlaybackSessionId): SessionGraph =
        core.http.get("/api/admin/playback-sessions/${id.value.encodeURLPathPart()}/graph").bodyOrThrow()

    /** Fails when the stream has ended, or when its device isn't connected anymore. */
    suspend fun controlSession(
        id: PlaybackSessionId,
        command: SessionCommand,
    ) {
        core.http
            .post("/api/admin/playback-sessions/${id.value.encodeURLPathPart()}/command") {
                contentType(ContentType.Application.Json)
                setBody<SessionCommand>(command)
            }.orThrow()
    }

    suspend fun getServerStats(): ServerStats {
        return core.http.get("/api/admin/stats").body()
    }

    /** What all users played in the last [days]. */
    suspend fun getPlaybackStats(days: Int): PlaybackStats {
        return core.http.get("/api/admin/playback-stats") { parameter("days", days) }.bodyOrThrow()
    }

    suspend fun getHealth(): List<HealthCheck> = core.http.get("/api/admin/health").bodyOrThrow()

    /** The messages the server remembers since the one with the id [after], the oldest first. */
    suspend fun getLogs(
        after: Long = 0,
        onlyProblems: Boolean = false,
    ): List<ServerLogEntry> =
        core.http
            .get("/api/admin/logs") {
                parameter("after", after)
                parameter("onlyProblems", onlyProblems)
            }.bodyOrThrow()

    suspend fun getTasks(): List<ServerTask> = core.http.get("/api/admin/tasks").bodyOrThrow()

    suspend fun startTask(id: String) = core.http.post("/api/admin/tasks/$id/start").orThrow()

    /** The graphics hardware that converts videos. */
    suspend fun getHardware(): HardwareStatus = core.http.get(HARDWARE).bodyOrThrow()

    /** Finds out again what it can do. Returns at once, [HardwareStatus.isDetecting] is true until it is done. */
    suspend fun detectHardware(): HardwareStatus = core.http.post("$HARDWARE/detect").bodyOrThrow()

    suspend fun getBackups(): BackupsResponse = core.http.get(BACKUPS).bodyOrThrow()

    /** Can take minutes for a large database, like [prepareRestore]. */
    suspend fun createBackup(): DatabaseBackup = core.http.post(BACKUPS).bodyOrThrow()

    /** Gives [onPart] the file part by part, as it can be larger than the memory. */
    suspend fun downloadBackup(
        name: String,
        onPart: suspend (ByteArray) -> Unit,
    ) = core.http.prepareGet(backupPath(name)).execute { response ->
        response.orThrow()
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(BACKUP_PART_BYTES)
        while (true) {
            val count = channel.readAvailable(buffer)
            if (count < 0) break
            if (count > 0) onPart(buffer.copyOf(count))
        }
    }

    suspend fun deleteBackup(name: String) = core.http.delete(backupPath(name)).orThrow()

    /** The backup replaces the database when the server starts the next time, unless it is cancelled before. */
    suspend fun prepareRestore(name: String) = core.http.post("${backupPath(name)}/restore").orThrow()

    suspend fun cancelRestore() = core.http.delete("$BACKUPS/restore").orThrow()

    /** Downloads need the session as a header. */
    fun backupPath(name: String): String = "$BACKUPS/${name.encodeURLPathPart()}"

    suspend fun getWebhooks(): List<WebhookInfo> = core.http.get(WEBHOOKS).bodyOrThrow()

    suspend fun createWebhook(webhook: WebhookBody): CreateWebhookResponse =
        core.http
            .post(WEBHOOKS) {
                contentType(ContentType.Application.Json)
                setBody(webhook)
            }.bodyOrThrow()

    suspend fun updateWebhook(
        id: String,
        webhook: WebhookBody,
    ) = core.http
        .put("$WEBHOOKS/$id") {
            contentType(ContentType.Application.Json)
            setBody(webhook)
        }.orThrow()

    suspend fun deleteWebhook(id: String) = core.http.delete("$WEBHOOKS/$id").orThrow()

    /** Sends a message at once, which can take some seconds. */
    suspend fun testWebhook(id: String): WebhookResult = core.http.post("$WEBHOOKS/$id/test").bodyOrThrow()

    /** The plugins in the folder of the server, only for administrators. */
    suspend fun getPlugins(): PluginsResponse = core.http.get(PLUGINS).bodyOrThrow()

    /** Looks for new, changed and removed files in the folder, which can take a while like [updatePlugin]. */
    suspend fun reloadPlugins(): PluginsResponse = core.http.post("$PLUGINS/reload").bodyOrThrow()

    suspend fun updatePlugin(
        id: String,
        plugin: PluginBody,
    ): PluginInfo =
        core.http
            .put("$PLUGINS/${id.encodeURLPathPart()}") {
                contentType(ContentType.Application.Json)
                setBody(plugin)
            }.bodyOrThrow()

    /** Server log lines as a stream of [Notification.ServerLog] payloads. */
    val logs: Flow<Notification.ServerLog>
        get() = notifications.notifications.filterIsInstance<Notification.ServerLog>()
}
