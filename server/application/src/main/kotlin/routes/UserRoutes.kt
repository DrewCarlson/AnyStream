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

import anystream.config.AnyStreamConfig
import anystream.data.UserSession
import anystream.db.DeleteUserResult
import anystream.db.SessionsDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.*
import anystream.models.api.*
import anystream.service.user.OidcLoginResult
import anystream.service.user.OidcProviderService
import anystream.service.user.UpdateUserResult
import anystream.service.user.UserService
import anystream.service.user.isTrustedRedirect
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.InternalServerError
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.Unauthorized
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.URLBuilder
import io.ktor.server.auth.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sessions.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withAnyPermission
import kotlin.time.Duration.Companion.seconds

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class UserRoutes(
    private val userService: UserService,
    private val sessionsDao: SessionsDao,
    private val config: AnyStreamConfig,
    private val oidcProviderService: OidcProviderService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            route("/users") {
                post { createUser() }
                get("/auth-types") { getAuthProviderTypes() }

                authenticate {
                    withAnyPermission(Permission.Global) {
                        route("/invite") {
                            get { getInviteCodes() }
                            post { createInviteCode() }
                            delete("/{inviteCode}") { deleteInviteCode() }
                        }
                    }
                }

                if (config.oidc.enable && config.oidc.provider != null) {
                    authenticate(config.oidc.provider.name) {
                        route("/oidc") {
                            get("/login") {
                                // automatically redirect to auth provider
                            }

                            get("/callback") { getOidcCallback() }
                        }
                    }
                }

                route("/session") {
                    authenticate {
                        get { getSession() }
                    }

                    get("/adopt") { getAdoptSession() }

                    authenticate(optional = true) {
                        post { createSession() }
                    }

                    post("/paired") { createPairedSession() }

                    post("/oidc") { createOidcSession() }

                    authenticate {
                        delete { deleteSession() }
                    }
                }

                authenticate {
                    withAnyPermission(Permission.Global) {
                        get { listUsers() }
                    }

                    route("/{user_id}") {
                        withAnyPermission(Permission.Global) {
                            get { getUser() }
                        }

                        put { updateUser() }

                        withAnyPermission(Permission.Global) {
                            delete { deleteUser() }
                        }
                    }
                }
            }

            webSocket("/ws/users/pair") {
                wsCreatePairSession()
            }
        }
    }

    suspend fun RoutingContext.createUser() {
        val body = runCatching { call.receive<CreateUserBody?>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)
        val createSession = call.parameters["createSession"]?.toBoolean() ?: true

        val result = userService.createUser(body)
        if (createSession && result is CreateUserResponse.Success) {
            call.sessions.getOrSet {
                UserSession(
                    userId = checkNotNull(result.user.id),
                    permissions = result.permissions,
                )
            }
        }
        call.respond(result)
    }

    suspend fun RoutingContext.getInviteCodes() {
        val session = call.sessions.get<UserSession>()!!
        call.respond(
            userService.getInvites(
                session.userId.takeUnless {
                    session.permissions.contains(Permission.Global)
                },
            ),
        )
    }

    suspend fun RoutingContext.createInviteCode() {
        val session = call.sessions.get<UserSession>()!!
        val permissions = runCatching { call.receive<Set<Permission>?>() }
            .getOrNull() ?: setOf(Permission.ViewCollection)

        val inviteCode = userService.createInviteCode(session.userId, permissions)
        if (inviteCode == null) {
            call.respond(InternalServerError)
        } else {
            call.respond(inviteCode)
        }
    }

    suspend fun RoutingContext.deleteInviteCode() {
        val session = call.sessions.get<UserSession>()!!
        val inviteCode = call.parameters["inviteCode"]
            ?: return call.respond(BadRequest)

        // Only allow user's without global permission to delete
        // their own InviteCodes.
        val result = userService.deleteInvite(
            inviteCode = inviteCode,
            byUserId = session.userId.takeUnless {
                session.permissions.contains(Permission.Global)
            },
        )
        call.respond(if (result) OK else NotFound)
    }

    suspend fun RoutingContext.getAuthProviderTypes() {
        val options = mutableListOf<AuthProviderType>(AuthProviderType.Internal)
        if (config.oidc.enable && config.oidc.provider != null) {
            options.add(
                AuthProviderType.Oidc(
                    providerName = config.oidc.provider.name,
                ),
            )
        }
        call.respond(options)
    }

    suspend fun RoutingContext.getOidcCallback() {
        val principal = call.principal<OAuthAccessTokenResponse.OAuth2>() ?: return call.respond(Unauthorized)
        val login = principal.state?.let(oidcProviderService.logins::finish)
            ?: return call.respond(BadRequest, "This login has expired, please try again.")

        val identity = oidcProviderService.getIdentity(principal.accessToken)
        when (val result = userService.loginWithOidc(identity)) {
            is OidcLoginResult.Denied -> {
                call.respond(Forbidden, result.message)
            }

            is OidcLoginResult.Success -> {
                val redirectUrl = login.redirectUrl ?: return call.respondRedirect("/")
                val location = URLBuilder(redirectUrl).apply {
                    parameters["code"] = oidcProviderService.logins.createCode(result.session)
                    parameters["isNewUser"] = result.isNewUser.toString()
                }
                call.respondRedirect(location.buildString())
            }
        }
    }

    suspend fun RoutingContext.createOidcSession() {
        val body = runCatching { call.receive<CreateOidcSessionBody?>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)
        val session = oidcProviderService.logins.redeemCode(body.code) ?: return call.respond(Forbidden)
        val user = userService.getUser(session.userId) ?: return call.respond(Forbidden)

        call.sessions.set(session)
        call.respond<CreateSessionResponse>(CreateSessionResponse.Success(user.toPublic(), session.permissions))
    }

    suspend fun RoutingContext.getSession() {
        val userSession = call.sessions.get<UserSession>()!!
        call.respond(
            CreateSessionResponse.Success(
                user = userService.getUser(userSession.userId)!!.toPublic(),
                permissions = userSession.permissions,
            ),
        )
    }

    suspend fun RoutingContext.getAdoptSession() {
        val sessionToken = call.request.queryParameters[UserSession.KEY]
            ?.let(::SessionId)
            ?: return call.respond(Unauthorized)
        val redirectLocation = call.request.queryParameters["redirect"] ?: "/"
        if (!isTrustedRedirect(redirectLocation, oidcProviderService.serverUrl(call)) && !isLocalPath(redirectLocation)) {
            return call.respond(BadRequest)
        }

        val sessionData: UserSession = sessionsDao
            .find(sessionToken)
            ?.run(json::decodeFromString)
            ?: return call.respond(NotFound)

        call.sessions.set(sessionData)
        call.respondRedirect(redirectLocation)
    }

    // Browsers treat `//host` and `/\host` as links to another site.
    private fun isLocalPath(location: String): Boolean = location.startsWith('/') && location.getOrNull(1).let { it != '/' && it != '\\' }

    suspend fun RoutingContext.createSession() {
        val body = runCatching { call.receive<CreateSessionBody?>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)

        val user = userService.getUserByName(body.username)
        val result = userService.createSession(body, call.principal())
            ?: return call.respond(Forbidden)
        if (user == null || result !is CreateSessionResponse.Success) return call.respond(result)

        call.sessions.set(UserSession(result.user.id, result.permissions))
        try {
            call.respond<CreateSessionResponse>(result)
        } finally {
            // The session is stored with the response, so a new password could not end it before.
            withContext(NonCancellable) {
                call.sessionId<UserSession>()?.let { userService.endOutdatedLogin(SessionId(it), user) }
            }
        }
    }

    suspend fun RoutingContext.createPairedSession() {
        val pairingCode = call.parameters["pairingCode"]!!
        val secret = call.parameters["secret"]!!

        val result = userService.verifyPairingSecret(pairingCode, secret)
        if (result is CreateSessionResponse.Success) {
            call.sessions.set(
                UserSession(
                    userId = checkNotNull(result.user.id),
                    permissions = result.permissions,
                ),
            )
        }

        if (result == null) {
            call.respond(Forbidden)
        } else {
            call.respond(result)
        }
    }

    suspend fun RoutingContext.deleteSession() {
        call.sessions.clear<UserSession>()
        call.respond(OK)
    }

    suspend fun RoutingContext.getUser() {
        val userId = UserId(call.parameters["user_id"]!!)
        val user = userService.getUser(userId)?.toPublic()
        if (user == null) {
            call.respond(NotFound)
        } else {
            call.respond(user)
        }
    }

    suspend fun RoutingContext.updateUser() {
        val session = call.sessions.get<UserSession>()!!
        val userId = UserId(call.parameters["user_id"]!!)
        val body = runCatching { call.receive<UpdateUserBody?>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)

        if (userId == session.userId) {
            when (val result = userService.updateUser(userId, body, call.sessionId<UserSession>()?.let(::SessionId))) {
                UpdateUserResult.Updated -> call.respond(OK)
                UpdateUserResult.NotFound -> call.respond(NotFound)
                is UpdateUserResult.Refused -> call.respond(UnprocessableEntity, result.error)
            }
        } else {
            call.respond(Forbidden)
        }
    }

    suspend fun RoutingContext.deleteUser() {
        val userId = UserId(call.parameters["user_id"]!!)
        val status = when (userService.deleteUser(userId)) {
            DeleteUserResult.DELETED -> OK
            DeleteUserResult.NOT_FOUND -> NotFound
            DeleteUserResult.LAST_ADMIN -> Conflict
        }
        call.respond(status)
    }

    suspend fun RoutingContext.listUsers() {
        call.respond(userService.getUsers().map(User::toPublic))
    }

    suspend fun DefaultWebSocketServerSession.wsCreatePairSession() {
        val pairingCode = userService.pairingCodes.start()
        var message: PairingMessage = PairingMessage.Idle
        try {
            sendSerialized<PairingMessage>(PairingMessage.Started(pairingCode))
            while (message == PairingMessage.Idle) {
                delay(1.seconds)
                // The device is gone, nobody is left to use the code.
                if (closeReason.isCompleted) return
                message = userService.pairingCodes[pairingCode] ?: PairingMessage.Failed
            }
            sendSerialized<PairingMessage>(message)
            close()
        } finally {
            // An authorized device still needs its code to create the session.
            if (message !is PairingMessage.Authorized) userService.pairingCodes.remove(pairingCode)
        }
    }
}
