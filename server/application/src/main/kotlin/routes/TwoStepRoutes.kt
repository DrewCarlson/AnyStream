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
import anystream.models.api.TwoStepCodeBody
import anystream.models.api.TwoStepError
import anystream.models.api.TwoStepPasswordBody
import anystream.models.api.TwoStepResult
import anystream.service.user.TwoStepLogin
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Conflict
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
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/** For the user who is signed in, see [TwoStepLogin]. Administrators remove it from others in [UserRoutes]. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class TwoStepRoutes(
    private val twoStepLogin: TwoStepLogin,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate(DEVICE_ONLY) {
                route("/two-step") {
                    get { call.respond(twoStepLogin.fetchStatus(userId())) }
                    post("/setup") { startSetup() }
                    post("/confirm") { confirmSetup() }
                    post("/recovery-codes") { replaceRecoveryCodes() }
                    post("/disable") { disable() }
                }
            }
        }
    }

    private fun RoutingContext.userId() = checkNotNull(call.principal<UserSession>()).userId

    private suspend fun RoutingContext.startSetup() {
        val password = receivePassword() ?: return
        when (val result = twoStepLogin.startSetup(userId(), password)) {
            is TwoStepResult.Done -> call.respond(result.value)
            is TwoStepResult.Refused -> respondError(result.error)
        }
    }

    private suspend fun RoutingContext.confirmSetup() {
        val body = runCatching { call.receive<TwoStepCodeBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        when (val result = twoStepLogin.confirmSetup(userId(), body.code)) {
            is TwoStepResult.Done -> call.respond(result.value)
            is TwoStepResult.Refused -> respondError(result.error)
        }
    }

    private suspend fun RoutingContext.replaceRecoveryCodes() {
        val password = receivePassword() ?: return
        when (val result = twoStepLogin.replaceRecoveryCodes(userId(), password)) {
            is TwoStepResult.Done -> call.respond(result.value)
            is TwoStepResult.Refused -> respondError(result.error)
        }
    }

    private suspend fun RoutingContext.disable() {
        val password = receivePassword() ?: return
        when (val result = twoStepLogin.disable(userId(), password)) {
            is TwoStepResult.Done -> call.respond(OK)
            is TwoStepResult.Refused -> respondError(result.error)
        }
    }

    /** Answers the request when there is none. */
    private suspend fun RoutingContext.receivePassword(): String? {
        val body = runCatching { call.receive<TwoStepPasswordBody>() }.getOrNull()
        if (body == null) call.respond(UnprocessableEntity)
        return body?.password
    }

    private suspend fun RoutingContext.respondError(error: TwoStepError) {
        error.retryAfterSeconds?.let { call.response.header(HttpHeaders.RetryAfter, it) }
        call.respond(if (error.reason == TwoStepError.Reason.TOO_MANY_ATTEMPTS) TooManyRequests else Conflict, error)
    }
}
