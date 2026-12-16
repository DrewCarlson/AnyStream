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
import anystream.service.stream.encoding.hardware.HardwareConversions
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.drewcarlson.ktor.permissions.withPermission

/** The graphics hardware that converts videos, and what it can do. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class HardwareRoutes(
    private val hardware: HardwareConversions,
    private val scope: CoroutineScope,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ConfigureSystem) {
                route("/admin/hardware") {
                    get { call.respond(hardware.getStatus()) }
                    post("/detect") {
                        // The answer already tells that it runs, as this is only suspended after the start.
                        scope.launch(start = CoroutineStart.UNDISPATCHED) { hardware.detectAgain() }
                        call.respond(hardware.getStatus())
                    }
                }
            }
        }
    }
}
