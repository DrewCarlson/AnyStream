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
import anystream.models.api.PluginBody
import anystream.service.plugins.PluginChangeException
import anystream.service.plugins.Plugins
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
import org.drewcarlson.ktor.permissions.withPermission

/** Only for administrators, as an enabled plugin can do everything. There is no way to add one with a request. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PluginRoutes(
    private val plugins: Plugins,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            withPermission(Permission.Global) {
                route("/admin/plugins") {
                    get { call.respond(plugins.find()) }
                    post("/reload") { call.respond(plugins.reload()) }
                    put("/{id}") { updatePlugin() }
                }
            }
        }
    }

    private suspend fun RoutingContext.updatePlugin() {
        val change = runCatching { call.receive<PluginBody>() }.getOrNull()
            ?: return call.respond(UnprocessableEntity, "The settings can't be read.")
        try {
            val plugin = plugins.update(call.parameters.getOrFail("id"), change) ?: return call.respond(NotFound)
            call.respond(plugin)
        } catch (e: PluginChangeException) {
            call.respond(UnprocessableEntity, e.message)
        }
    }
}
