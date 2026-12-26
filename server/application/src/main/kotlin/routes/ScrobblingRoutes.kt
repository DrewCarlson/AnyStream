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
import anystream.di.ServerScope
import anystream.models.api.ScrobbleLoginResult
import anystream.models.api.ScrobbleService
import anystream.models.api.ScrobbleTokenBody
import anystream.service.scrobble.ScrobbleException
import anystream.service.scrobble.Scrobbling
import anystream.service.user.HouseholdService
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail

/** The accounts of the current user at other services, nobody else can see or change them. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ScrobblingRoutes(
    private val scrobbling: Scrobbling,
    private val householdService: HouseholdService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            route("/scrobbling") {
                get { call.respond(scrobbling.findConnections(userId())) }
                route("/{service}") {
                    put { if (canConnect()) connect() }
                    delete { disconnect() }
                    post("/login") { if (canConnect()) startLogin() }
                    post("/login/{id}") { checkLogin() }
                }
            }
        }
    }

    private fun RoutingContext.session() = checkNotNull(call.principal<UserSession>())

    private fun RoutingContext.userId() = session().userId

    private fun RoutingContext.service() = ScrobbleService.entries.find { it.name == call.parameters["service"] }

    /** Answers the request when not. */
    private suspend fun RoutingContext.canConnect(): Boolean =
        !householdService.isBorrowed(session()).also {
            if (it) call.respond(Forbidden, "Sign in with your password to connect an account.")
        }

    private suspend fun RoutingContext.connect() {
        val service = service() ?: return call.respond(NotFound)
        val body = runCatching { call.receive<ScrobbleTokenBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val problem = scrobbling.connect(userId(), service, body.token.trim())
        if (problem == null) call.respond(OK) else call.respond(BadRequest, problem)
    }

    private suspend fun RoutingContext.disconnect() {
        scrobbling.disconnect(userId(), service() ?: return call.respond(NotFound))
        call.respond(OK)
    }

    private suspend fun RoutingContext.startLogin() {
        val service = service() ?: return call.respond(NotFound)
        explainFailure { call.respond(scrobbling.startLogin(userId(), service) ?: return call.respond(NotFound)) }
    }

    private suspend fun RoutingContext.checkLogin() =
        explainFailure { call.respond(ScrobbleLoginResult(scrobbling.checkLogin(userId(), call.parameters.getOrFail("id")))) }

    private suspend inline fun RoutingContext.explainFailure(respond: () -> Unit) {
        try {
            respond()
        } catch (e: ScrobbleException) {
            call.respond(BadRequest, e.message)
        }
    }
}
