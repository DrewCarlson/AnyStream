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

import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.RenameRequest
import anystream.models.api.RenameResponse
import anystream.models.api.RenameScope
import anystream.models.api.RenameToken
import anystream.service.rename.RenamePlans
import anystream.service.rename.RenameProblem
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withPermission
import java.io.IOException

@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<RoutingController>())
@Inject
class RenameRoutes(
    private val plans: RenamePlans,
    private val access: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/library/renames") {
            authenticate {
                withPermission(Permission.ManageCollection) {
                    post("/plans") {
                        respondToManager { RenameResponse(page = plans.start(it, contentAccess(access), call.receive<RenameScope>())) }
                    }
                    post("/page") { respondToManager { RenameResponse(page = plans.page(it, call.receive<RenameRequest>())) } }
                    post("/review") { respondToManager { RenameResponse(review = plans.review(it, call.receive<RenameRequest>())) } }
                    post("/changes") { respondToManager { RenameResponse(review = plans.changes(it, call.receive<RenameToken>())) } }
                    post("/apply") { respondToManager { RenameResponse(run = plans.apply(it, call.receive<RenameToken>().token)) } }
                    post(
                        "/status",
                    ) { respondToManager { RenameResponse(run = plans.status(it, call.receive<RenameToken>().token, false)) } }
                    post("/stop") { respondToManager { RenameResponse(run = plans.status(it, call.receive<RenameToken>().token, true)) } }
                    post("/undo") { respondToManager { RenameResponse(review = plans.undo(it, call.receive<RenameToken>().token)) } }
                    get("/history") { respondToManager { RenameResponse(history = plans.history(it)) } }
                }
            }
        }
    }

    private suspend fun RoutingContext.respondToManager(action: suspend (UserId) -> RenameResponse) {
        val owner = currentUserId() ?: return call.respond(HttpStatusCode.Forbidden)
        val response = try {
            withContext(Dispatchers.IO) { action(owner) }
        } catch (e: RenameProblem) {
            RenameResponse(problem = e.message)
        } catch (_: IOException) {
            RenameResponse(problem = "Couldn't read the files. Check the library folder and try again.")
        }
        call.respond(response)
    }
}
