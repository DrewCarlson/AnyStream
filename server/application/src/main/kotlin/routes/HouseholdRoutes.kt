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
import anystream.models.SessionId
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.AddAccountBody
import anystream.models.api.HouseholdError
import anystream.models.api.PROFILE_NAME_LENGTH_MAX
import anystream.models.api.PinBody
import anystream.models.api.ProfileBody
import anystream.models.api.SwitchProfileBody
import anystream.models.api.isValidPin
import anystream.service.stream.StreamService
import anystream.service.user.AddProfileResult
import anystream.service.user.HouseholdService
import anystream.service.user.SwitchProfileResult
import anystream.util.DEVICE_ONLY
import anystream.util.TrustedProxies
import anystream.util.clientDevice
import anystream.util.isValid
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.PreconditionFailed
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
import io.ktor.server.sessions.sessionId
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withAnyPermission

/** The people who share a device, see [HouseholdService]. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class HouseholdRoutes(
    private val householdService: HouseholdService,
    private val streamService: StreamService,
    private val trustedProxies: TrustedProxies,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate(DEVICE_ONLY) {
                withAnyPermission(Permission.ViewCollection) {
                    route("/household") {
                        route("/profiles") {
                            get { call.respond(householdService.fetchProfiles(session())) }
                            post { createProfile() }
                            route("/{userId}") {
                                put { updateProfile() }
                                delete { deleteProfile() }
                                put("/pin") { updatePin() }
                            }
                        }
                        route("/accounts") {
                            post { addAccount() }
                            delete("/{userId}") { removeAccount() }
                        }
                        post("/switch") { switchProfile() }
                    }
                }
            }
        }
    }

    private fun RoutingContext.session(): UserSession = checkNotNull(call.principal<UserSession>())

    /** Answers the request when the user can't manage the profile. */
    private suspend fun RoutingContext.findProfile(): User? =
        householdService.findManaged(session(), UserId(call.parameters["userId"]!!)).also { if (it == null) call.respond(NotFound) }

    private suspend fun RoutingContext.receiveProfile(): ProfileBody? {
        val body = runCatching { call.receive<ProfileBody>() }.getOrNull()
        val name = body?.name?.trim().orEmpty()
        val isValid = name.length in 1..PROFILE_NAME_LENGTH_MAX && body?.access?.isValid != false && body?.ownerPin.isValidOrNull
        if (body == null || !isValid) {
            call.respond(UnprocessableEntity)
            return null
        }
        return ProfileBody(name, body.avatarColor, body.access, body.ownerPin)
    }

    private val String?.isValidOrNull: Boolean get() = this == null || isValidPin(this)

    private suspend fun RoutingContext.createProfile() {
        val body = receiveProfile() ?: return
        respondAdded(householdService.createProfile(session(), body))
    }

    private suspend fun RoutingContext.addAccount() {
        val body = runCatching { call.receive<AddAccountBody>() }.getOrNull()
        if (body == null || !body.pin.isValidOrNull || !body.ownerPin.isValidOrNull) return call.respond(UnprocessableEntity)
        respondAdded(householdService.addAccount(session(), body, trustedProxies.clientAddress(call)))
    }

    private suspend fun RoutingContext.respondAdded(result: AddProfileResult) {
        when (result) {
            is AddProfileResult.Added -> {
                call.respond(result.profile)
            }

            is AddProfileResult.Refused -> {
                val error = result.error
                error.login?.retryAfterSeconds?.let { call.response.header(HttpHeaders.RetryAfter, it) }
                // Older clients take a conflict for too many profiles.
                call.respond(if (error.reason == HouseholdError.Reason.OWNER_PIN_REQUIRED) PreconditionFailed else Conflict, error)
            }
        }
    }

    private suspend fun RoutingContext.removeAccount() {
        if (householdService.isBorrowed(session())) return call.respond(Forbidden)
        val isRemoved = householdService.removeAccount(session(), UserId(call.parameters["userId"]!!))
        call.respond(if (isRemoved) OK else NotFound)
    }

    private suspend fun RoutingContext.updateProfile() {
        val profile = findProfile() ?: return
        val body = receiveProfile() ?: return
        withContext(NonCancellable) {
            householdService.updateProfile(profile, body)
            if (body.access != null) streamService.endForbiddenSessions(profile.id)
        }
        call.respond(OK)
    }

    private suspend fun RoutingContext.updatePin() {
        val profile = findProfile() ?: return
        if (householdService.isBorrowed(session())) return call.respond(Forbidden)
        val body = runCatching { call.receive<PinBody>() }.getOrNull()
        if (body == null || body.pin?.let(::isValidPin) == false) return call.respond(UnprocessableEntity)
        call.respond(if (householdService.updatePin(profile, body.pin)) OK else PreconditionFailed)
    }

    private suspend fun RoutingContext.deleteProfile() {
        val profile = findProfile() ?: return
        // Only administrators delete users who sign in by themselves.
        if (profile.householdId == null) return call.respond(Forbidden)
        call.respond(if (householdService.deleteProfile(profile)) OK else NotFound)
    }

    private suspend fun RoutingContext.switchProfile() {
        val body = runCatching { call.receive<SwitchProfileBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val sessionId = SessionId(checkNotNull(call.sessionId<UserSession>()))
        when (val result = householdService.switchProfile(sessionId, session(), body.userId, body.pin, call.clientDevice())) {
            // The token is not in the header, because that still has the one of the session before.
            is SwitchProfileResult.Switched -> {
                call.respond(result.response)
            }

            SwitchProfileResult.NotFound -> {
                call.respond(NotFound)
            }

            SwitchProfileResult.WrongPin -> {
                call.respond(Forbidden)
            }

            SwitchProfileResult.PinRequired -> {
                call.respond(Conflict)
            }

            SwitchProfileResult.OwnerPinRequired -> {
                call.respond(PreconditionFailed)
            }

            is SwitchProfileResult.TooManyAttempts -> {
                call.response.header(HttpHeaders.RetryAfter, result.wait.inWholeSeconds + 1)
                call.respond(TooManyRequests)
            }
        }
    }
}
