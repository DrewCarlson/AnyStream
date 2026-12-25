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

import anystream.di.ServerScope
import anystream.jobs.PreviewStore
import anystream.models.Permission
import anystream.service.health.ServerHealth
import anystream.service.logs.ServerLogs
import anystream.service.stats.ServerStatsService
import anystream.service.stream.StreamService
import anystream.service.stream.getPlaybackSessions
import anystream.service.tasks.ServerTasks
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission

/** What administrators need to find problems. Stats and playback sessions are also sent by [NotificationsRoute]. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class AdminRoutes(
    private val serverStatsService: ServerStatsService,
    private val serverTasks: ServerTasks,
    private val serverHealth: ServerHealth,
    private val serverLogs: ServerLogs,
    private val streamService: StreamService,
    private val previewStore: PreviewStore,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate {
                withPermission(Permission.ConfigureSystem) {
                    route("/admin") {
                        get("/stats") {
                            call.respond(serverStatsService.snapshot())
                        }
                        get("/playback-sessions") { call.respond(streamService.getPlaybackSessions(previewStore)) }
                        get("/health") { call.respond(serverHealth.check()) }
                        get("/logs") {
                            val after = call.parameters["after"]?.toLongOrNull() ?: 0
                            call.respond(serverLogs.find(after, onlyProblems = call.parameters["onlyProblems"].toBoolean()))
                        }
                        get("/tasks") { call.respond(serverTasks.get()) }
                        post("/tasks/{id}/start") {
                            call.respond(if (serverTasks.start(call.parameters.getOrFail("id"))) Accepted else NotFound)
                        }
                    }
                }
            }
        }
    }
}
