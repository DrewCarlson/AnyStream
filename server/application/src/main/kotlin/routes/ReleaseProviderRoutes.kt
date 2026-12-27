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
import anystream.models.Permission
import anystream.models.ReleaseProviderId
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProvidersResponse
import anystream.service.acquisition.ProviderSettings
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.drewcarlson.ktor.permissions.withPermission

/** The settings of the sites that are searched for releases. Their keys are never part of an answer. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ReleaseProviderRoutes(
    private val settings: ProviderSettings,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            withPermission(Permission.ConfigureSystem) {
                route("/release-providers") {
                    get { call.respond(ReleaseProvidersResponse(settings.findAll())) }
                    route("/{id}") {
                        put {
                            val body = receiveSettings() ?: return@put
                            call.respond(settings.update(id(), body) ?: return@put call.respond(NotFound))
                        }
                        post("/check") {
                            val body = receiveSettings() ?: return@post
                            call.respond(settings.check(id(), body) ?: return@post call.respond(NotFound))
                        }
                    }
                }
            }
        }
    }

    private fun RoutingContext.id() = ReleaseProviderId(call.parameters.getOrFail("id"))

    /** Answers itself and returns null when something is wrong with them. */
    private suspend fun RoutingContext.receiveSettings(): ReleaseProviderBody? {
        val body = try {
            call.receive<ReleaseProviderBody>()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        val problem = if (body == null) "The settings aren't valid" else settings.findProblem(id(), body)
        if (problem == null) return body
        call.respond(UnprocessableEntity, problem)
        return null
    }
}
