/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.models.Permission
import anystream.models.api.AddTorrentBody
import anystream.models.api.TorrentError
import anystream.models.api.TorrentProblem
import anystream.service.torrent.TorrentException
import anystream.service.torrent.Torrents
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.ServiceUnavailable
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class TorrentRoutes(
    private val torrents: Torrents,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate {
                withAnyPermission(Permission.ManageTorrents) {
                    route("/torrents") {
                        get { answer { torrents.getAll() } }
                        post { addTorrent() }
                        get("/global") { answer { torrents.getTransferInfo() } }
                        route("/{hash}") {
                            get("/files") { answer { torrents.getFiles(hash()) } }
                            post("/pause") { change { torrents.pause(hash()) } }
                            post("/resume") { change { torrents.resume(hash()) } }
                            delete { deleteTorrent() }
                        }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.addTorrent() {
        val body = runCatching { call.receive<AddTorrentBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        change { torrents.add(body.magnetUrl) }
    }

    private suspend fun RoutingContext.deleteTorrent() {
        val deleteFiles = when (val value = call.request.queryParameters["deleteFiles"]) {
            null -> false
            else -> value.toBooleanStrictOrNull() ?: return call.respond(UnprocessableEntity)
        }
        change { torrents.delete(hash(), deleteFiles) }
    }

    private fun RoutingContext.hash(): String = call.parameters["hash"]!!

    private suspend fun RoutingContext.change(request: suspend () -> Unit) {
        answer {
            request()
            NoContent
        }
    }

    private suspend inline fun <reified T : Any> RoutingContext.answer(request: () -> T) {
        val result = try {
            request()
        } catch (e: TorrentException) {
            return call.respond(e.problem.status, TorrentError(e.problem))
        }
        call.respond(result)
    }

    private val TorrentProblem.status: HttpStatusCode
        get() = when (this) {
            TorrentProblem.NOT_CONFIGURED,
            TorrentProblem.UNREACHABLE,
            TorrentProblem.LOGIN_REFUSED,
            TorrentProblem.UNEXPECTED_ANSWER,
            -> ServiceUnavailable

            TorrentProblem.INVALID_MAGNET_LINK -> UnprocessableEntity

            TorrentProblem.ALREADY_ADDED -> Conflict

            TorrentProblem.NOT_FOUND -> NotFound
        }
}
