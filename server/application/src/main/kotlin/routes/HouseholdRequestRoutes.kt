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
import anystream.models.Permission
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.AskToJoinBody
import anystream.models.api.DeclineToJoinBody
import anystream.models.api.FindUsersBody
import anystream.models.api.JoinHouseholdBody
import anystream.models.api.JoinProblem
import anystream.models.api.JoinRequestError
import anystream.models.api.UserPrivacy
import anystream.models.api.isValidPin
import anystream.service.user.FindUsersResult
import anystream.service.user.HouseholdRequestService
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

/** Asking others to join a household, see [HouseholdRequestService]. Only for users who have signed in by themselves. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class HouseholdRequestRoutes(
    private val service: HouseholdRequestService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate(DEVICE_ONLY) {
                withAnyPermission(Permission.ViewCollection) {
                    route("/household") {
                        route("/requests") {
                            get { withSelf { call.respond(service.fetchRequests(it)) } }
                            post { ask() }
                            post("/search") { search() }
                            route("/{id}") {
                                delete { withSelf { respondFound(service.withdraw(it, requestId)) } }
                                post("/accept") { withSelf { accept(it) } }
                                post("/decline") { withSelf { decline(it) } }
                            }
                        }
                        route("/blocked") {
                            get { withSelf { call.respond(service.fetchBlocked(it)) } }
                            delete("/{userId}") { withSelf { respondFound(service.unblock(it, UserId(call.parameters["userId"]!!))) } }
                        }
                        route("/privacy") {
                            get { withSelf { call.respond(UserPrivacy(service.canBeFound(it))) } }
                            put { withSelf { updatePrivacy(it) } }
                        }
                    }
                }
            }
        }
    }

    private fun RoutingContext.session(): UserSession = checkNotNull(call.principal<UserSession>())

    /** No request has 0. */
    private val RoutingContext.requestId: Int get() = call.parameters["id"]?.toIntOrNull() ?: 0

    private suspend fun RoutingContext.withSelf(action: suspend RoutingContext.(User) -> Unit) {
        val user = service.findSelf(session()) ?: return call.respond(Forbidden)
        action(user)
    }

    private suspend inline fun <reified T : Any> RoutingContext.receiveOrNull(): T? = runCatching { call.receive<T>() }.getOrNull()

    private suspend fun RoutingContext.respondFound(isFound: Boolean) = call.respond(if (isFound) OK else NotFound)

    private suspend fun RoutingContext.search() {
        val body = receiveOrNull<FindUsersBody>() ?: return call.respond(UnprocessableEntity)
        when (val result = service.findUsers(session(), body.name)) {
            null -> {
                call.respond(Forbidden)
            }

            is FindUsersResult.Found -> {
                call.respond(result.users)
            }

            is FindUsersResult.TooManyAttempts -> {
                call.response.header(HttpHeaders.RetryAfter, result.wait.inWholeSeconds + 1)
                call.respond(TooManyRequests)
            }
        }
    }

    private suspend fun RoutingContext.ask() =
        withSelf { user ->
            val body = receiveOrNull<AskToJoinBody>()
            when {
                user.joinedHouseholdId != null -> call.respond(Forbidden)
                body == null || body.ownerPin?.let(::isValidPin) == false -> call.respond(UnprocessableEntity)
                else -> respond(service.ask(session(), body.userId, body.ownerPin))
            }
        }

    private suspend fun RoutingContext.accept(user: User) {
        val body = receiveOrNull<JoinHouseholdBody>()
        if (body == null || body.pin?.let(::isValidPin) == false) return call.respond(UnprocessableEntity)
        respond(service.accept(user, requestId, body.pin))
    }

    private suspend fun RoutingContext.decline(user: User) {
        val body = receiveOrNull<DeclineToJoinBody>() ?: return call.respond(UnprocessableEntity)
        respondFound(service.decline(user, requestId, body.block))
    }

    private suspend fun RoutingContext.updatePrivacy(user: User) {
        val body = receiveOrNull<UserPrivacy>() ?: return call.respond(UnprocessableEntity)
        service.updateCanBeFound(user, body.canBeFound)
        call.respond(OK)
    }

    private suspend fun RoutingContext.respond(error: JoinRequestError?) =
        when {
            error == null -> call.respond(OK)
            error.problem == JoinProblem.NOT_FOUND -> call.respond(NotFound, error)
            else -> call.respond(Conflict, error)
        }
}
