/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.service.livetv.LibraryChannels
import anystream.service.livetv.LiveDirectory
import anystream.service.livetv.RefusedChannel
import anystream.service.livetv.StaleChannel
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<RoutingController>())
@Inject
class LiveTvRoutes(
    private val directory: LiveDirectory,
    private val channels: LibraryChannels,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            route("/live-tv") {
                withAnyPermission(Permission.ViewCollection) {
                    get("guide") {
                        handle { user ->
                            val q = call.request.queryParameters
                            directory.guide(
                                user,
                                q["from"]?.toLong(),
                                q["until"]?.toLong(),
                                q["page"]?.toInt() ?: 0,
                                q.getAll("id").orEmpty().toSet(),
                            )
                        }
                    }
                    post("tune") { handle { directory.tune(it, call.receive()) } }
                    get("reminders") { handle { directory.reminders(it) } }
                    put("preferences/{id}") { handle { directory.preference(it, requireNotNull(call.parameters["id"]), call.receive()) } }
                }
                withAnyPermission(Permission.ConfigureSystem) {
                    get("editor") { handle { channels.editor(it.userId) } }
                    get("search") {
                        handle {
                            val q = call.request.queryParameters
                            channels.search(it.userId, q["q"].orEmpty(), q["channel"])
                        }
                    }
                    post("preview") { handle { channels.preview(it.userId, call.receive()) } }
                    post("channels") { handle { channels.save(it.userId, call.receive()) } }
                    delete("channels/{id}") {
                        handle {
                            channels.delete(
                                it.userId,
                                requireNotNull(call.parameters["id"]),
                                requireNotNull(call.request.queryParameters["revision"]).toLong(),
                            )
                            HttpStatusCode.NoContent
                        }
                    }
                }
            }
        }
    }

    private suspend inline fun <reified T : Any> RoutingContext.handle(block: (UserSession) -> T?) {
        call.response.header("Cache-Control", "private, no-store")
        try {
            val result = block(checkNotNull(call.principal()))
            if (result == null) call.respond(HttpStatusCode.NotFound) else call.respond(result)
        } catch (_: StaleChannel) {
            call.respond(HttpStatusCode.Conflict)
        } catch (refused: RefusedChannel) {
            call.respondText(refused.message, status = HttpStatusCode.UnprocessableEntity)
        } catch (_: IllegalArgumentException) {
            call.respond(HttpStatusCode.UnprocessableEntity)
        }
    }
}
