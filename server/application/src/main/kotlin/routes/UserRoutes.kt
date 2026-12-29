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
import anystream.data.UserLogin
import anystream.data.UserSession
import anystream.db.DeleteUserResult
import anystream.db.HouseholdDao
import anystream.db.UserAccessDao
import anystream.db.UserLimitsDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.*
import anystream.models.api.*
import anystream.service.stream.StreamService
import anystream.service.user.HouseholdService
import anystream.service.user.LoginResult
import anystream.service.user.ManageUserResult
import anystream.service.user.OidcLoginResult
import anystream.service.user.OidcProviderService
import anystream.service.user.SignupResult
import anystream.service.user.UpdateUserResult
import anystream.service.user.UserService
import anystream.service.user.isTrustedRedirect
import anystream.util.DEVICE_ONLY
import anystream.util.SqlSessionStorage
import anystream.util.TrustedProxies
import anystream.util.clientDevice
import anystream.util.isValid
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.InternalServerError
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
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
    private val sessionStorage: SqlSessionStorage,
    private val trustedProxies: TrustedProxies,
    private val config: AnyStreamConfig,
    private val oidcProviderService: OidcProviderService,
    private val userAccessDao: UserAccessDao,
    private val householdDao: HouseholdDao,
    private val householdService: HouseholdService,
    private val userLimitsDao: UserLimitsDao,
    private val streamService: StreamService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            route("/users") {
                post { createUser() }
                get("/auth-types") { getAuthProviderTypes() }

                authenticate(DEVICE_ONLY) {
                    withAnyPermission(Permission.Global) {
                        route("/invite") {
                            get { getInviteCodes() }
                            get("/options") { call.respond(userService.inviteOptions) }
                            post { createInviteCode() }
                            delete("/{inviteCode}") { deleteInviteCode() }
                        }
                    }
                }

                if (config.oidc.enable && config.oidc.provider != null) {
                    get("/oidc/login") { call.respondRedirect(oidcProviderService.loginUrl(call)) }

                    authenticate(config.oidc.provider.name) {
                        route("/oidc") {
                            get("/start") {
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

                    post { createSession() }

                    post("/paired") { createPairedSession() }

                    post("/oidc") { createOidcSession() }

                    authenticate(DEVICE_ONLY) {
                        delete { deleteSession() }
                        get("/list") { listDevices() }
                        delete("/list/{id}") { endDevice() }
                        post("/revoke-others") { endOtherDevices() }
                        route("/pairing/{code}") {
                            get { findPairingDevice() }
                            delete { declinePairing() }
                        }
                    }
                }

                authenticate(DEVICE_ONLY) {
                    withAnyPermission(Permission.Global) {
                        get { listUsers() }
                        get("/admin") { listManagedUsers() }
                    }

                    route("/{user_id}") {
                        withAnyPermission(Permission.Global) {
                            get { getUser() }
                        }

                        put { updateUser() }

                        withAnyPermission(Permission.Global) {
                            delete { deleteUser() }
                            put("/permissions") { changePermissions() }
                            put("/disabled") { changeDisabled() }
                            put("/limits") { changeLimits() }
                            route("/access") {
                                get { getAccess() }
                                put { changeAccess() }
                            }
                            post("/password") { resetPassword() }
                            delete("/two-step") { manageUser(userService::removeTwoStepLogin) }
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

        val result = when (val signup = userService.signup(body, trustedProxies.clientAddress(call))) {
            is SignupResult.Answered -> {
                signup.response
            }

            is SignupResult.TooManyAttempts -> {
                call.response.header(HttpHeaders.RetryAfter, signup.wait.inWholeSeconds + 1)
                return call.respond(TooManyRequests)
            }
        }
        if (createSession && result is CreateUserResponse.Success) {
            userService.getUser(result.user.id)?.let { startSession(UserLogin(it, result.permissions)) }
        }
        call.respond(result)
    }

    /**
     * Replaces the session of the request, so nobody who knew its token gets into the account.
     * Returns false when the account changed since the user logged in, see [SqlSessionStorage.create].
     */
    private suspend fun RoutingContext.startSession(login: UserLogin): Boolean {
        val sessionId = sessionStorage.create(login, call.clientDevice()) ?: return false
        call.sessions.clear<UserSession>()
        call.response.header(UserSession.KEY, sessionId.value)
        return true
    }

    /** Only administrators get those of others. */
    private fun UserSession.inviteCreator(): UserId? = userId.takeUnless { permissions.contains(Permission.Global) }

    /** Those that were used up or ended only with `past`, as older clients would offer their links. */
    suspend fun RoutingContext.getInviteCodes() {
        val session = call.sessions.get<UserSession>()!!
        call.respond(userService.getInvites(session.inviteCreator(), includesPast = call.parameters["past"] == "1"))
    }

    suspend fun RoutingContext.createInviteCode() {
        val session = call.sessions.get<UserSession>()!!
        val body = receiveInvite() ?: return call.respond(UnprocessableEntity)
        userService.findInviteProblem(body)?.let { return call.respond(UnprocessableEntity, it) }

        val invite = userService.createInvite(session.userId, body)
        if (invite == null) {
            call.respond(InternalServerError)
        } else {
            call.respond(invite)
        }
    }

    /** Null when it can't be read. Older clients only send the permissions, or nothing that can be used. */
    private suspend fun RoutingContext.receiveInvite(): CreateInviteBody? {
        val body = runCatching { json.parseToJsonElement(call.receiveText()) }.getOrNull()
        return if (body is JsonObject) {
            runCatching { json.decodeFromJsonElement<CreateInviteBody>(body) }.getOrNull()?.takeIf { it.access.isValid }
        } else {
            val permissions = runCatching { json.decodeFromJsonElement<Set<Permission>>(body!!) }.getOrNull()
            CreateInviteBody(permissions ?: setOf(Permission.ViewCollection))
        }
    }

    suspend fun RoutingContext.deleteInviteCode() {
        val session = call.sessions.get<UserSession>()!!
        val inviteCode = call.parameters["inviteCode"]
            ?: return call.respond(BadRequest)

        val creator = session.inviteCreator()
        val result = if (call.parameters["forget"] == "1") {
            userService.deleteInvite(inviteCode, creator)
        } else {
            userService.endInvite(inviteCode, creator)
        }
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
        val login = principal.state?.let { oidcProviderService.finishLogin(call, it) }
            ?: return oidcProviderService.respondUnknownLogin(call)

        val identity = oidcProviderService.findIdentity(principal.accessToken)
            ?: return oidcProviderService.respondError(call, login, OidcLoginError.PROVIDER_UNAVAILABLE)
        val result = oidcProviderService.attempt("A login with OIDC failed") { userService.loginWithOidc(identity) }
        when (result) {
            null -> {
                oidcProviderService.respondError(call, login, OidcLoginError.FAILED)
            }

            is OidcLoginResult.Denied -> {
                oidcProviderService.respondError(call, login, result.error)
            }

            is OidcLoginResult.Success -> {
                val redirectUrl = login.redirectUrl ?: return call.respondRedirect("/")
                val location = URLBuilder(redirectUrl).apply {
                    parameters["code"] = oidcProviderService.logins.createCode(result.login, login.codeChallenge)
                    parameters["isNewUser"] = result.isNewUser.toString()
                }
                call.respondRedirect(location.buildString())
            }
        }
    }

    suspend fun RoutingContext.createOidcSession() {
        val body = runCatching { call.receive<CreateOidcSessionBody?>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)
        respondLogin(oidcProviderService.logins.redeemCode(body.code, body.codeVerifier))
    }

    private suspend fun RoutingContext.respondLogin(login: UserLogin?) {
        if (login != null && startSession(login)) {
            call.respond(login.toResponse())
        } else {
            call.respond(Forbidden)
        }
    }

    private fun UserLogin.toResponse(): CreateSessionResponse = CreateSessionResponse.Success(user.toPublic(), permissions)

    suspend fun RoutingContext.getSession() {
        val userSession = checkNotNull(call.principal<UserSession>())
        val user = userService.getUser(userSession.userId) ?: return call.respond(Unauthorized)
        call.respond(
            CreateSessionResponse.Success(
                user = user.toPublic(),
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

        val sessionData = sessionStorage.find(sessionToken) ?: return call.respond(NotFound)

        call.sessions.set(sessionData)
        call.respondRedirect(redirectLocation)
    }

    // Browsers treat `//host` and `/\host` as links to another site, and skip tabs and line breaks.
    private fun isLocalPath(location: String): Boolean =
        location.startsWith('/') && location.getOrNull(1).let { it != '/' && it != '\\' } && location.none(Char::isISOControl)

    suspend fun RoutingContext.createSession() {
        val body = runCatching { call.receive<CreateSessionBody?>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)

        when (val result = userService.login(body, currentSessionId(), trustedProxies.clientAddress(call))) {
            is LoginResult.Refused -> {
                result.error.retryAfterSeconds?.let { call.response.header(HttpHeaders.RetryAfter, it) }
                // Always a success, older apps only show the reason then.
                call.respond<CreateSessionResponse>(result.error)
            }

            is LoginResult.Paired -> {
                call.respond(result.login.toResponse())
            }

            is LoginResult.Success -> {
                if (startSession(result.login)) {
                    call.respond(result.login.toResponse())
                } else {
                    // The password or the account changed in this moment.
                    call.respond<CreateSessionResponse>(
                        CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT),
                    )
                }
            }
        }
    }

    suspend fun RoutingContext.createPairedSession() {
        val pairingCode = call.parameters["pairingCode"] ?: return call.respond(BadRequest)
        val secret = call.parameters["secret"] ?: return call.respond(BadRequest)
        respondLogin(userService.redeemPairing(pairingCode, secret))
    }

    suspend fun RoutingContext.findPairingDevice() {
        val device = userService.pairingCodes.scan(call.parameters["code"]!!, trustedProxies.clientAddress(call))
        if (device == null) call.respond(NotFound) else call.respond(device)
    }

    suspend fun RoutingContext.declinePairing() {
        call.respond(if (userService.pairingCodes.decline(call.parameters["code"]!!)) NoContent else NotFound)
    }

    /** Null when the token of the request isn't valid. */
    private fun RoutingContext.currentSessionId(): SessionId? =
        call.sessionId<UserSession>()?.takeIf { call.sessions.get<UserSession>() != null }?.let(::SessionId)

    suspend fun RoutingContext.listDevices() {
        val session = call.sessions.get<UserSession>()!!
        val current = currentSessionId()
        val sessions = sessionStorage.fetchSessions(session.userId)
        val profiles = if (sessions.all { it.userId == session.userId }) emptyList() else householdDao.fetchMembers(session.userId)
        val devices = sessions
            .map {
                UserDevice(
                    id = it.publicId,
                    name = it.deviceName,
                    client = it.client,
                    signedInAt = it.createdAt,
                    lastSeenAt = it.lastSeenAt,
                    isCurrent = it.id == current,
                    profileName = profiles.firstOrNull { profile -> profile.id == it.userId && profile.id != session.userId }?.displayName,
                )
            }.sortedWith(compareByDescending(UserDevice::isCurrent).thenByDescending { it.lastSeenAt ?: it.signedInAt })
        call.respond(devices)
    }

    suspend fun RoutingContext.endDevice() {
        val session = call.sessions.get<UserSession>()!!
        if (householdService.isBorrowed(session)) return call.respond(Forbidden)
        call.respond(if (sessionStorage.endSession(session.userId, call.parameters["id"]!!)) OK else NotFound)
    }

    suspend fun RoutingContext.endOtherDevices() {
        val session = call.sessions.get<UserSession>()!!
        if (householdService.isBorrowed(session)) return call.respond(Forbidden)
        sessionStorage.endOthers(session.userId, checkNotNull(currentSessionId()))
        call.respond(OK)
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
            when (val result = userService.updateUser(userId, body, currentSessionId())) {
                UpdateUserResult.Updated -> {
                    call.respond(OK)
                }

                UpdateUserResult.NotFound -> {
                    call.respond(NotFound)
                }

                is UpdateUserResult.Refused -> {
                    call.respond(UnprocessableEntity, result.error)
                }

                is UpdateUserResult.TooManyAttempts -> {
                    call.response.header(HttpHeaders.RetryAfter, result.wait.inWholeSeconds + 1)
                    call.respond(TooManyRequests)
                }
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

    suspend fun RoutingContext.listManagedUsers() {
        call.respond(userService.getManagedUsers())
    }

    suspend fun RoutingContext.changePermissions() {
        val permissions = runCatching { call.receive<Set<Permission>>() }.getOrNull()
        if (permissions.isNullOrEmpty()) return call.respond(UnprocessableEntity)
        manageUser { userId, adminId -> userService.changePermissions(userId, permissions, adminId) }
    }

    suspend fun RoutingContext.changeDisabled() {
        val isDisabled = runCatching { call.receive<Boolean>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        manageUser { userId, adminId -> userService.changeDisabled(userId, isDisabled, adminId) }
    }

    suspend fun RoutingContext.getAccess() {
        val userId = UserId(call.parameters["user_id"]!!)
        if (userService.getUser(userId) == null) return call.respond(NotFound)
        call.respond(userAccessDao.fetchLimits(userId))
    }

    suspend fun RoutingContext.changeAccess() {
        val userId = UserId(call.parameters["user_id"]!!)
        val access = runCatching { call.receive<ContentAccess>() }.getOrNull()?.takeIf { it.isValid }
            ?: return call.respond(UnprocessableEntity)
        val isKnown = withContext(NonCancellable) {
            userAccessDao.save(userId, access).also {
                // It also limits the profiles that the user manages.
                householdDao.fetchMembers(userId).forEach { member -> streamService.endForbiddenSessions(member.id) }
            }
        }
        call.respond(if (isKnown) OK else NotFound)
    }

    /** What is playing continues, the next stream is limited. */
    suspend fun RoutingContext.changeLimits() {
        val userId = UserId(call.parameters["user_id"]!!)
        val limits = runCatching { call.receive<UserStreamLimits>() }.getOrNull()?.takeIf { it.isValid }
            ?: return call.respond(UnprocessableEntity)
        call.respond(if (userLimitsDao.save(userId, limits)) OK else NotFound)
    }

    private val UserStreamLimits.isValid: Boolean
        get() = maxStreams.let { it == null || it > 0 } && maxBitrate.let { it == null || it >= MIN_BANDWIDTH_LIMIT }

    suspend fun RoutingContext.resetPassword() {
        val body = runCatching { call.receive<ResetPasswordBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        manageUser { userId, adminId -> userService.resetPassword(userId, body.password, adminId) }
    }

    private suspend fun RoutingContext.manageUser(change: suspend (userId: UserId, adminId: UserId) -> ManageUserResult) {
        val adminId = call.sessions.get<UserSession>()!!.userId
        when (val result = change(UserId(call.parameters["user_id"]!!), adminId)) {
            ManageUserResult.Changed -> call.respond(OK)
            ManageUserResult.NotFound -> call.respond(NotFound)
            is ManageUserResult.Refused -> call.respond(Conflict, ChangeUserError(result.reason))
            is ManageUserResult.InvalidPassword -> call.respond(UnprocessableEntity, result.error)
        }
    }

    suspend fun DefaultWebSocketServerSession.wsCreatePairSession() {
        // Older apps don't know all messages.
        val wantsDetails = call.parameters["details"]?.toBoolean() == true
        val pairingCode = userService.pairingCodes.start(call.clientDevice(), trustedProxies.clientAddress(call))
        var message: PairingMessage = PairingMessage.Idle
        var isScanned = false
        try {
            sendSerialized<PairingMessage>(PairingMessage.Started(pairingCode, acceptsLinks = true))
            while (message == PairingMessage.Idle) {
                delay(1.seconds)
                // The device is gone, nobody is left to use the code.
                if (closeReason.isCompleted) return
                if (wantsDetails && !isScanned && userService.pairingCodes.isScanned(pairingCode)) {
                    isScanned = true
                    sendSerialized<PairingMessage>(PairingMessage.Scanned)
                }
                message = userService.pairingCodes[pairingCode] ?: PairingMessage.Failed
            }
            if (message == PairingMessage.Declined && !wantsDetails) message = PairingMessage.Failed
            sendSerialized<PairingMessage>(message)
            close()
        } finally {
            // An authorized device still needs its code to create the session.
            if (message !is PairingMessage.Authorized) userService.pairingCodes.remove(pairingCode)
        }
    }
}
