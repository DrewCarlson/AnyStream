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
import anystream.models.ApiKey
import anystream.models.api.API_KEY_NAME_LENGTH_MAX
import anystream.models.api.ApiKeyInfo
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.service.user.ApiKeys
import anystream.service.user.HouseholdService
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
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
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import kotlin.time.Clock

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ApiKeyRoutes(
    private val apiKeys: ApiKeys,
    private val householdService: HouseholdService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            route("/api-keys") {
                get { call.respond(apiKeys.findAll(session().userId).map { it.toInfo() }) }
                post { createKey() }
                delete("/{id}") {
                    call.respond(if (apiKeys.delete(session().userId, call.parameters.getOrFail("id"))) OK else NotFound)
                }
            }
        }
    }

    private fun RoutingContext.session() = checkNotNull(call.principal<UserSession>())

    private suspend fun RoutingContext.createKey() {
        if (householdService.isBorrowed(session())) return call.respond(Forbidden, "Sign in with your password to create a key.")
        val body = runCatching { call.receive<CreateApiKeyBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val name = body.name.trim()
        if (name.length !in 1..API_KEY_NAME_LENGTH_MAX) return call.respond(UnprocessableEntity, "The name is missing or too long")
        if (body.expiresAt.let { it != null && it <= Clock.System.now() }) {
            return call.respond(UnprocessableEntity, "Choose an expiration date in the future")
        }
        val (key, stored) = apiKeys.create(session(), name, body.isReadOnly, body.expiresAt)
        call.respond(CreateApiKeyResponse(key, stored.toInfo()))
    }

    private fun ApiKey.toInfo() = ApiKeyInfo(id, name, isReadOnly, createdAt, expiresAt, lastUsedAt)
}
