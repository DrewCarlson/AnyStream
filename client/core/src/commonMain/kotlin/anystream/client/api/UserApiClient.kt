/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.client.api

import anystream.client.AnyStreamClientException
import anystream.client.SignedIn
import anystream.client.StartGate
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.TrackPreferences
import anystream.models.UpdateUserBody
import anystream.models.UpdateUserError
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.UserStreamLimits
import anystream.models.api.ApiKeyInfo
import anystream.models.api.AuthProviderType
import anystream.models.api.ChangeUserError
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.CreateInviteBody
import anystream.models.api.CreateOidcSessionBody
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateUserBody
import anystream.models.api.CreateUserResponse
import anystream.models.api.HistoryEntry
import anystream.models.api.HistoryResponse
import anystream.models.api.Invite
import anystream.models.api.InviteOptions
import anystream.models.api.ManagedUser
import anystream.models.api.PairingDevice
import anystream.models.api.PairingMessage
import anystream.models.api.PersonalStats
import anystream.models.api.ResetPasswordBody
import anystream.models.api.UserDevice
import io.ktor.client.call.body
import io.ktor.client.plugins.websocket.receiveDeserialized
import io.ktor.client.plugins.websocket.wss
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.MethodNotAllowed
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.buildUrl
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.http.path
import io.ktor.http.takeFrom
import io.ktor.serialization.WebsocketDeserializeException
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate

class UserApiClient(
    private val core: AnyStreamApiCore,
) {
    val authenticated: Flow<Boolean> =
        core.sessionManager.tokenFlow
            .map { it != null }
            .distinctUntilChanged()
    val permissions: Flow<Set<Permission>?> = core.sessionManager.permissionsFlow
    val user: Flow<UserPublic?> = core.sessionManager.userFlow

    /** The user with their permissions, null when signed out. */
    val login: Flow<Pair<UserPublic, Set<Permission>>?> = core.sessionManager.loginFlow
    val token: String?
        get() = core.sessionManager.fetchToken()

    /** What is asked after the start of the app, before anything of the user is shown or played. */
    val startGate: Flow<StartGate> = core.sessionManager.gateFlow

    /** With the gate that belongs to the user, null when signed out. */
    val signedIn: Flow<SignedIn?> = core.sessionManager.signedInFlow

    /** Whether somebody is signed in and has passed the [startGate]. */
    val hasEntered: Flow<Boolean> = signedIn.map { it?.gate?.isOpen == true }.distinctUntilChanged()

    fun signedIn(): SignedIn? = core.sessionManager.fetchSignedIn()

    fun startGate(): StartGate = core.sessionManager.fetchGate()

    fun isAuthenticated(): Boolean {
        return core.sessionManager.fetchToken() != null
    }

    fun userPermissions(): Set<Permission> {
        return core.sessionManager.fetchPermissions() ?: emptySet()
    }

    fun hasPermission(permission: Permission): Boolean {
        return userPermissions().run { contains(Permission.Global) || contains(permission) }
    }

    fun authedUser(): UserPublic? {
        return core.sessionManager.fetchUser()
    }

    /** Another tab of the browser changed what is stored. */
    fun reloadSession() = core.sessionManager.reload()

    suspend fun createUser(
        username: String,
        password: String,
        inviteCode: String?,
        rememberUser: Boolean = true,
    ): CreateUserResponse =
        core.http
            .post("/api/users") {
                contentType(ContentType.Application.Json)
                parameter("createSession", rememberUser)
                setBody(CreateUserBody(username, password, inviteCode))
            }.bodyOrThrow<CreateUserResponse>()
            .also { response ->
                if (rememberUser && response is CreateUserResponse.Success) {
                    core.sessionManager.writeUser(response.user)
                    core.sessionManager.writePermissions(response.permissions)
                }
            }

    suspend fun getUser(id: String): UserPublic {
        return core.http.get("/api/users/$id").bodyOrThrow()
    }

    suspend fun getUsers(): List<UserPublic> {
        return core.http.get("/api/users").bodyOrThrow()
    }

    suspend fun getManagedUsers(): List<ManagedUser> = core.http.get("/api/users/admin").bodyOrThrow()

    /** Returns why the server refused the change, or null when it was made. */
    suspend fun changePermissions(
        userId: UserId,
        permissions: Set<Permission>,
    ): ChangeUserError? =
        core.http
            .put("/api/users/${userId.value}/permissions") {
                contentType(ContentType.Application.Json)
                setBody(permissions)
            }.changeUserError()

    /** What the user plays but can no longer see ends. */
    suspend fun changeAccess(
        userId: UserId,
        access: ContentAccess,
    ) {
        core.http
            .put("/api/users/${userId.value}/access") {
                contentType(ContentType.Application.Json)
                setBody(access)
            }.orThrow()
    }

    /** They apply to the next stream of the user. */
    suspend fun changeLimits(
        userId: UserId,
        limits: UserStreamLimits,
    ) {
        core.http
            .put("/api/users/${userId.value}/limits") {
                contentType(ContentType.Application.Json)
                setBody(limits)
            }.orThrow()
    }

    /** Returns why the server refused the change, or null when it was made. */
    suspend fun changeDisabled(
        userId: UserId,
        isDisabled: Boolean,
    ): ChangeUserError? =
        core.http
            .put("/api/users/${userId.value}/disabled") {
                contentType(ContentType.Application.Json)
                setBody(isDisabled)
            }.changeUserError()

    /** Returns why the server refused the change, or null when it was made. */
    suspend fun resetPassword(
        userId: UserId,
        password: String,
    ): ChangeUserError? =
        core.http
            .post("/api/users/${userId.value}/password") {
                contentType(ContentType.Application.Json)
                setBody(ResetPasswordBody(password))
            }.changeUserError()

    /**
     * For a user who can't create codes any more, signs them out everywhere.
     * Returns why the server refused the change, or null when it was made.
     */
    suspend fun removeTwoStepLogin(userId: UserId): ChangeUserError? =
        core.http.delete("/api/users/${userId.value}/two-step").changeUserError()

    private suspend fun HttpResponse.changeUserError(): ChangeUserError? {
        if (status == Conflict) return body()
        orThrow()
        return null
    }

    /** The devices the user is signed in with. */
    suspend fun getDevices(): List<UserDevice> = core.http.get("/api/users/session/list").bodyOrThrow()

    /** @param id of a [UserDevice], which can have been signed out already. */
    suspend fun signOutDevice(id: String) {
        val response = core.http.delete("/api/users/session/list/$id")
        if (response.status != NotFound) response.orThrow()
    }

    suspend fun signOutOtherDevices() {
        core.http.post("/api/users/session/revoke-others").orThrow()
    }

    /**
     * Returns why the server refused the new password, or null when the user was updated.
     * It fails with [io.ktor.http.HttpStatusCode.TooManyRequests] after too many wrong passwords.
     */
    suspend fun updateUser(
        userId: UserId,
        displayName: String,
        password: String?,
        currentPassword: String?,
    ): UpdateUserError? {
        val response = core.http.put("/api/users/${userId.value}") {
            contentType(ContentType.Application.Json)
            setBody(
                UpdateUserBody(
                    displayName = displayName,
                    password = password,
                    currentPassword = currentPassword,
                ),
            )
        }
        if (response.status == UnprocessableEntity) return response.body()
        response.orThrow()
        return null
    }

    /** What the user played, the newest is first. */
    suspend fun getHistory(cursor: String? = null): HistoryResponse =
        core.http.get("/api/history") { if (cursor != null) parameter("cursor", cursor) }.bodyOrThrow()

    /** @param id of a [HistoryEntry], which can have been deleted already. */
    suspend fun deleteHistoryEntry(id: Int) {
        val response = core.http.delete("/api/history/$id")
        if (response.status != NotFound) response.orThrow()
    }

    suspend fun deleteHistory() {
        core.http.delete("/api/history").orThrow()
    }

    /**
     * Sums up the history of the user.
     *
     * @param to the last day, which is part of it.
     * @param zoneId where the days begin, like "Europe/Berlin".
     */
    suspend fun getStats(
        from: LocalDate,
        to: LocalDate,
        zoneId: String,
    ): PersonalStats =
        core.http
            .get("/api/history/stats") {
                parameter("from", from)
                parameter("to", to)
                parameter("zone", zoneId)
            }.bodyOrThrow()

    suspend fun getTrackPreferences(): TrackPreferences = core.http.get("/api/track-preferences").bodyOrThrow()

    suspend fun updateTrackPreferences(preferences: TrackPreferences): TrackPreferences {
        return core.http
            .put("/api/track-preferences") {
                contentType(ContentType.Application.Json)
                setBody(preferences)
            }.bodyOrThrow()
    }

    suspend fun deleteUser(id: String) {
        core.http.delete("/api/users/$id").orThrow()
    }

    /** @param code only for users with two-step login, see [CreateSessionResponse.Error.codeError]. */
    suspend fun login(
        username: String,
        password: String,
        pairing: Boolean = false,
        code: String? = null,
    ): CreateSessionResponse {
        return core.http
            .post("/api/users/session") {
                contentType(ContentType.Application.Json)
                setBody(CreateSessionBody(username, password, code))
            }.bodyOrThrow<CreateSessionResponse>()
            .also { response ->
                if (!pairing && response is CreateSessionResponse.Success) {
                    core.sessionManager.writeUser(response.user)
                    core.sessionManager.writePermissions(response.permissions)
                }
            }
    }

    /** False when the [code] has expired or was used before. */
    suspend fun completeOidcAuth(
        code: String,
        codeVerifier: String,
    ): Boolean {
        val response = core.http.post("/api/users/session/oidc") {
            contentType(ContentType.Application.Json)
            setBody(CreateOidcSessionBody(code, codeVerifier))
        }
        if (response.status == Forbidden) return false
        // The session token is stored from the response header.
        val body = response.bodyOrThrow<CreateSessionResponse>()
        return if (body is CreateSessionResponse.Success) {
            core.sessionManager.writeUser(body.user)
            core.sessionManager.writePermissions(body.permissions)
            true
        } else {
            false
        }
    }

    suspend fun logout() {
        val token = core.sessionManager.fetchToken() ?: return
        core.sessionManager.clear()
        try {
            withContext(NonCancellable) {
                core.http.delete("/api/users/session") {
                    header(AnyStreamApiCore.SESSION_KEY, token)
                }
            }
        } catch (_: Throwable) {
            // TODO: log failed to terminate session
        }
    }

    /**
     * Signs in at a server that a phone has told. It only replaces the current server once the phone has approved the code.
     *
     * @param onCode gets the code to approve.
     * @return null when the server can't be reached, or nobody approved the code.
     */
    suspend fun joinServer(
        serverUrl: String,
        onCode: (pairingCode: String) -> Unit,
    ): CreateSessionResponse? {
        var hasCode = false
        val approval = createPairingSession(serverUrl).firstOrNull { message ->
            if (message is PairingMessage.Started && !hasCode) {
                hasCode = true
                onCode(message.pairingCode)
            }
            message is PairingMessage.Authorized || message == PairingMessage.Failed || message == PairingMessage.Declined
        } as? PairingMessage.Authorized ?: return null
        return createPairedSession(approval.pairingCode, approval.secret, serverUrl)
    }

    /** @param serverUrl another server than the current one, which it replaces when signing in works. */
    suspend fun createPairedSession(
        pairingCode: String,
        secret: String,
        serverUrl: String? = null,
    ): CreateSessionResponse {
        val answer = core.http.post("/api/users/session/paired") {
            useServer(serverUrl)
            parameter("pairingCode", pairingCode)
            parameter("secret", secret)
        }
        val response = answer.bodyOrThrow<CreateSessionResponse>()
        if (response !is CreateSessionResponse.Success) return response
        if (serverUrl == null) {
            core.sessionManager.writeUser(response.user)
            core.sessionManager.writePermissions(response.permissions)
        } else {
            val token = answer.headers[AnyStreamApiCore.SESSION_KEY] ?: return CreateSessionResponse.Error()
            // First, so that the token is never sent to the server before.
            core.replaceServerUrl(serverUrl)
            core.sessionManager.replace(token, response.user, response.permissions)
        }
        return response
    }

    /**
     * What waits for its [code] to be approved. Its name and client are null when the server is older and can't tell them.
     *
     * @return null when nothing waits for it at this server, or not any more.
     */
    suspend fun findPairingDevice(code: String): PairingDevice? {
        val response = core.http.get(pairingPath(code))
        return when {
            response.status == NotFound -> null

            // Older servers answer with the page of the web client.
            response.status.isSuccess() && response.contentType()?.match(ContentType.Application.Json) != true -> PairingDevice()

            else -> response.bodyOrThrow()
        }
    }

    /** The device is told that nobody signs it in. */
    suspend fun declinePairing(code: String) = core.http.delete(pairingPath(code)).orThrow()

    private fun pairingPath(code: String) = "/api/users/session/pairing/${code.encodeURLPathPart()}"

    private fun HttpRequestBuilder.usePairing(serverUrl: String?) {
        useServer(serverUrl)
        parameter("details", true)
    }

    /** @param serverUrl another server than the current one. */
    @OptIn(DelicateCoroutinesApi::class)
    fun createPairingSession(serverUrl: String? = null): Flow<PairingMessage> =
        channelFlow {
            core.http.wss(path = "/api/ws/users/pair", request = { usePairing(serverUrl) }) {
                while (!incoming.isClosedForReceive) {
                    try {
                        trySend(receiveDeserialized<PairingMessage>())
                    } catch (_: WebsocketDeserializeException) {
                        // ignored
                    } catch (_: ClosedReceiveChannelException) {
                        // ignored
                    }
                }
            }
        }

    suspend fun fetchAuthTypes(): List<AuthProviderType> {
        return core.http.get("/api/users/auth-types").bodyOrThrow()
    }

    /** Also those that nobody can use any more. Older servers don't have these. */
    suspend fun getInvites(): List<Invite> = core.http.get("/api/users/invite") { parameter("past", "1") }.bodyOrThrow()

    /** Null for a server that is too old to have some. */
    suspend fun getInviteOptions(): InviteOptions? {
        val response = core.http.get("/api/users/invite/options")
        // A server that doesn't know the address answers with the web client, if it has one.
        val isWebPage = response.status.isSuccess() && response.contentType()?.match(ContentType.Application.Json) != true
        if (response.status == NotFound || response.status == MethodNotAllowed || isWebPage) return null
        return response.bodyOrThrow()
    }

    suspend fun createInvite(body: CreateInviteBody): Invite =
        core.http
            .post("/api/users/invite") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.bodyOrThrow()

    /** Nobody can use its link any more, while the accounts stay. Also fine when it is gone already. */
    suspend fun endInvite(secret: String) {
        val response = core.http.delete("/api/users/invite/$secret")
        if (response.status != NotFound) response.orThrow()
    }

    /** Also removes it from the list. */
    suspend fun forgetInvite(secret: String) {
        val response = core.http.delete("/api/users/invite/$secret") { parameter("forget", "1") }
        if (response.status != NotFound) response.orThrow()
    }

    /** Those of the current user, the newest first. */
    suspend fun getApiKeys(): List<ApiKeyInfo> = core.http.get("/api/api-keys").bodyOrThrow()

    suspend fun createApiKey(key: CreateApiKeyBody): CreateApiKeyResponse {
        return core.http
            .post("/api/api-keys") {
                contentType(ContentType.Application.Json)
                setBody(key)
            }.bodyOrThrow()
    }

    /** Also fine when it was revoked before. */
    suspend fun deleteApiKey(id: String) {
        try {
            core.http.delete("/api/api-keys/$id").orThrow()
        } catch (e: AnyStreamClientException) {
            if (e.response?.status != NotFound) throw e
        }
    }

    /** Whoever completes the login has to know the secret of the [codeChallenge], see [createCodeVerifier]. */
    fun getOidcLoginUrl(
        redirectUrl: String,
        codeChallenge: String,
    ): String {
        return buildUrl {
            takeFrom(core.serverUrl.orEmpty())
            path("/api/users/oidc/login")
            parameters["redirect_url"] = redirectUrl
            parameters["code_challenge"] = codeChallenge
            parameters["error_redirect"] = "true"
        }.toString()
    }
}
