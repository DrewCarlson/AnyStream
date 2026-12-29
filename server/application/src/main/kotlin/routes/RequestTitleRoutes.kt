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

import anystream.acquisition.tracking.Requester
import anystream.data.UserSession
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.RequestProblem
import anystream.service.requests.RequestLookup
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withAnyPermission

/** Finds movies and shows that users can request. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class RequestTitleRoutes(
    private val lookup: RequestLookup,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                route("/requests") {
                    get("/search") { search() }
                    route("/titles/{id}") {
                        get {
                            answerAcquisition { lookup.findPage(titleId(), requester(), canApprove()) ?: throw titleNotFound() }
                        }
                        get("/options") {
                            answerAcquisition { lookup.findOptions(titleId(), requester(), canApprove()) ?: throw titleNotFound() }
                        }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.search() {
        val query = call.request.queryParameters["query"]
            ?.trim()
            ?.ifEmpty { null } ?: return call.respond(UnprocessableEntity)
        answerAcquisition { lookup.search(query, requester(), canApprove()) }
    }

    /** Also for what the user is too young for. */
    private fun titleNotFound() = RequestException(RequestProblem.TITLE_NOT_FOUND)

    private fun RoutingContext.titleId(): String = call.parameters.getOrFail("id")

    private suspend fun RoutingContext.requester() = Requester(currentUserId(), contentAccess(userAccessDao))

    private fun RoutingContext.canApprove(): Boolean =
        Permission.check(Permission.ManageTorrents, checkNotNull(call.principal<UserSession>()).permissions)
}
