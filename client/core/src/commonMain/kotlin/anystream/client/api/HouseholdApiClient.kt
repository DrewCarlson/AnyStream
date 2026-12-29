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
package anystream.client.api

import anystream.client.KnownHousehold
import anystream.client.PinCheck
import anystream.client.StartGate
import anystream.client.json
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AddAccountBody
import anystream.models.api.AskToJoinBody
import anystream.models.api.DeclineToJoinBody
import anystream.models.api.ExtraViewingTimeBody
import anystream.models.api.FindUsersBody
import anystream.models.api.HouseholdError
import anystream.models.api.JoinHouseholdBody
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestError
import anystream.models.api.JoinRequestsResponse
import anystream.models.api.Notification
import anystream.models.api.PinBody
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.SwitchProfileBody
import anystream.models.api.SwitchProfileResponse
import anystream.models.api.UserPrivacy
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.PreconditionFailed
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

sealed class SwitchProfileResult {
    data object Switched : SwitchProfileResult()

    data object WrongPin : SwitchProfileResult()

    /** The user can manage the server, and has to set a PIN before others can switch to them. */
    data object PinRequired : SwitchProfileResult()

    /** The user needs a PIN for themself first, otherwise they couldn't switch back. */
    data object OwnPinRequired : SwitchProfileResult()

    data object NotFound : SwitchProfileResult()

    data class TooManyAttempts(
        val wait: Duration,
    ) : SwitchProfileResult()

    /** The server can't be reached, and this device can't check the PIN itself. */
    data object Unreachable : SwitchProfileResult()
}

sealed class AddProfileResult {
    data class Added(
        val profile: Profile,
    ) : AddProfileResult()

    data class Refused(
        val error: HouseholdError,
    ) : AddProfileResult()
}

sealed class FindUsersResult {
    data class Found(
        val users: List<UserPublic>,
    ) : FindUsersResult()

    data class TooManyAttempts(
        val wait: Duration,
    ) : FindUsersResult()
}

/** The requests to join a household from and to one user. */
data class OwnJoinRequests(
    val userId: UserId?,
    /** Null for older servers, and for those who can't use them. */
    val response: JoinRequestsResponse?,
) {
    val received: List<JoinRequest> get() = response?.received.orEmpty()
}

private val REFRESH_TIMEOUT = 5.seconds

/** Somebody without a PIN waits for it. */
private val ENTER_TIMEOUT = 2.seconds

/** The people who share this device. */
class HouseholdApiClient(
    private val core: AnyStreamApiCore,
    notifications: Flow<Notification> = emptyFlow(),
) {
    private val _requests = MutableStateFlow<OwnJoinRequests?>(null)

    /** Null until the server has answered. Up to date during [keepRequests]. */
    val requests: StateFlow<OwnJoinRequests?> = _requests.asStateFlow()

    /** Emits once at the start, after each change of the requests and after a new connection. */
    val changes: Flow<Unit> = notifications.changesOf { it is Notification.HouseholdRequestsChanged }

    /** Keeps [requests] up to date for whoever is signed in, until it is cancelled. */
    suspend fun keepRequests() =
        core.keepUpToDate(
            changes,
            onUser = { if (_requests.value?.userId != it) _requests.value = null },
            refresh = ::refreshRequests,
        )

    private suspend fun refreshRequests(): Boolean =
        core.refreshOwn(load = { OwnJoinRequests(it, getRequests()) }, replace = { _requests.value = it })

    /** Null when the server is too old, or for profiles and accounts that are used in the household of somebody else. */
    suspend fun getRequests(): JoinRequestsResponse? {
        val response = core.http.get(REQUESTS)
        return if (response.isUnknown || response.status == Forbidden) null else response.bodyOrThrow()
    }

    /** By what [JoinRequestsResponse.finding] allows. */
    suspend fun findUsers(name: String): FindUsersResult {
        val response = core.http.post("$REQUESTS/search") { jsonBody(FindUsersBody(name)) }
        if (response.status == TooManyRequests) return FindUsersResult.TooManyAttempts(response.retryAfter)
        return FindUsersResult.Found(response.bodyOrThrow())
    }

    /** @return why nobody was asked, null when it is done. */
    suspend fun askToJoin(body: AskToJoinBody): JoinRequestError? = core.http.post(REQUESTS) { jsonBody(body) }.toJoinError()

    /** @return why the user can't join, null when they have. */
    suspend fun join(
        id: Int,
        pin: String? = null,
    ): JoinRequestError? = core.http.post("$REQUESTS/$id/accept") { jsonBody(JoinHouseholdBody(pin)) }.toJoinError()

    /** @param block whether the same user can't ask again. */
    suspend fun decline(
        id: Int,
        block: Boolean = false,
    ) {
        core.http.post("$REQUESTS/$id/decline") { jsonBody(DeclineToJoinBody(block)) }.orThrow()
        refreshRequests()
    }

    suspend fun withdraw(id: Int) {
        val response = core.http.delete("$REQUESTS/$id")
        if (response.status != NotFound) response.orThrow()
        refreshRequests()
    }

    private suspend fun HttpResponse.toJoinError(): JoinRequestError? {
        val error = if (status.isSuccess()) null else bodyAsText().readOrNull<JoinRequestError>()
        if (error == null) orThrow()
        refreshRequests()
        return error
    }

    /** Whose requests the user doesn't get. */
    suspend fun getBlocked(): List<UserPublic> {
        val response = core.http.get("/api/household/blocked")
        return if (response.isUnknown) emptyList() else response.bodyOrThrow()
    }

    suspend fun unblock(userId: UserId) {
        val response = core.http.delete("/api/household/blocked/${userId.value}")
        if (response.status != NotFound) response.orThrow()
    }

    suspend fun getPrivacy(): UserPrivacy = core.http.get(PRIVACY).bodyOrThrow()

    suspend fun updatePrivacy(privacy: UserPrivacy) = core.http.put(PRIVACY) { jsonBody(privacy) }.orThrow()

    /** A server that doesn't know the address answers with the web client, if it has one. */
    private val HttpResponse.isUnknown: Boolean
        get() = status == NotFound || (status.isSuccess() && contentType()?.match(ContentType.Application.Json) != true)

    private val HttpResponse.retryAfter: Duration get() = (headers[HttpHeaders.RetryAfter]?.toIntOrNull() ?: 60).seconds

    /** Everyone who this device can switch to, or null when the server is too old to have some. */
    suspend fun getProfiles(): List<Profile>? {
        val userId = core.sessionManager.fetchUser()?.id
        val response = core.http.get("/api/household/profiles")
        val profiles = if (response.isUnknown) null else response.bodyOrThrow<List<Profile>>()
        if (profiles == null && userId != null) checkHasNoProfiles(userId)
        profiles?.forEach { core.sessionManager.updateUser(it.user) }
        if (userId != null) core.sessionManager.updateHousehold(userId, profiles.orEmpty())
        return profiles
    }

    /**
     * Proxies answer like a server without profiles while the real one is restarted, and so do networks with a login page.
     * That may not open the app or replace what this device knows.
     */
    private suspend fun checkHasNoProfiles(userId: UserId) {
        val known = core.sessionManager.householdStore.of(userId)
        val isServer = when {
            known != null -> known.profiles.isEmpty()
            core.sessionManager.fetchGate().isOpen -> true
            else -> core.http.get("/api/library").let { it.status.isSuccess() && !it.isUnknown }
        }
        if (!isServer) error("This isn't the answer of the server")
    }

    /** Asks the server when this device doesn't know whether there is a PIN. For what can be started without a screen. */
    suspend fun findGate(): StartGate {
        if (core.sessionManager.fetchGate() == StartGate.UNKNOWN) refreshKnown(REFRESH_TIMEOUT)
        return core.sessionManager.fetchGate()
    }

    /** What this device knows without the server, null until it has answered once. */
    val known: StateFlow<KnownHousehold?> = core.sessionManager.householdStore.household

    /** Keeps [known] up to date for whoever is signed in, until it is cancelled. Has to run when the first screen is shown. */
    suspend fun keepKnown() {
        core.sessionManager.onLaunched()
        core.keepUpToDate(changes, onUser = {}, refresh = { core.refreshOwn(load = { getProfiles() }, replace = {}) })
    }

    /** Only for this device, and only matters as long as nobody else uses it. */
    fun setAsksForPin(asks: Boolean) = core.sessionManager.householdStore.setAsksForPin(asks)

    /** @return false when it takes too long or fails, which counts as no connection. */
    private suspend fun refreshKnown(timeout: Duration): Boolean =
        try {
            withTimeoutOrNull(timeout) {
                // It may still be read from the storage.
                core.serverUrlFlow.filterNotNull().first()
                getProfiles()
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }

    /** Opens the app after its start for a user without a PIN. */
    suspend fun enter(): SwitchProfileResult {
        val userId = core.sessionManager.fetchUser()?.id ?: return SwitchProfileResult.NotFound
        // A PIN may have been set on another device since.
        val isConfirmed = refreshKnown(ENTER_TIMEOUT)
        val known = core.sessionManager.householdStore.of(userId) ?: return SwitchProfileResult.Unreachable
        if (known.own?.hasPin == true) return SwitchProfileResult.WrongPin
        if (isConfirmed) core.sessionManager.pass(userId) else core.sessionManager.passUnconfirmed(userId)
        return SwitchProfileResult.Switched
    }

    /** Checks the PIN of the current user, without the server if there is no connection to it. Also opens the app after its start. */
    suspend fun confirmPin(pin: String): SwitchProfileResult {
        val userId = core.sessionManager.fetchUser()?.id ?: return SwitchProfileResult.NotFound
        var refused: SwitchProfileResult = SwitchProfileResult.Unreachable
        if (refreshKnown(REFRESH_TIMEOUT)) {
            if (core.sessionManager.householdStore
                    .of(userId)
                    ?.own
                    ?.hasPin == false
            ) {
                core.sessionManager.pass(userId)
                return SwitchProfileResult.Switched
            }
            try {
                refused = switchProfile(userId, pin)
                if (refused == SwitchProfileResult.WrongPin) core.sessionManager.householdStore.forget(userId, pin)
                // Somebody else may have tried on another device.
                if (refused !is SwitchProfileResult.TooManyAttempts) return refused
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // The connection is gone since.
            }
        }
        return when (val check = core.sessionManager.householdStore.check(userId, pin)) {
            PinCheck.Right -> {
                core.sessionManager.pass(userId)
                SwitchProfileResult.Switched
            }

            PinCheck.Wrong -> {
                SwitchProfileResult.WrongPin
            }

            PinCheck.Unknown -> {
                refused
            }

            is PinCheck.Wait -> {
                SwitchProfileResult.TooManyAttempts(check.duration)
            }
        }
    }

    suspend fun createProfile(body: ProfileBody): AddProfileResult =
        core.http
            .post("/api/household/profiles") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.toAddResult()

    /** Adds an account that has its own login, with the password that the other person enters. */
    suspend fun addAccount(body: AddAccountBody): AddProfileResult =
        core.http
            .post("/api/household/accounts") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.toAddResult()

    private suspend fun HttpResponse.toAddResult(): AddProfileResult {
        if (status != Conflict && status != PreconditionFailed) return AddProfileResult.Added(bodyOrThrow())
        // Older servers only refuse too many, and don't say why.
        val error = runCatching { json.decodeFromString<HouseholdError>(bodyAsText()) }
            .getOrElse { HouseholdError(HouseholdError.Reason.TOO_MANY_PROFILES) }
        return AddProfileResult.Refused(error)
    }

    /** Also for the own account, which leaves the household then. The account itself is kept. */
    suspend fun removeAccount(userId: UserId) {
        val response = core.http.delete("/api/household/accounts/${userId.value}")
        if (response.status != NotFound) response.orThrow()
    }

    suspend fun updateProfile(
        userId: UserId,
        body: ProfileBody,
    ) {
        core.http
            .put("/api/household/profiles/${userId.value}") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.orThrow()
    }

    /** @param pin null removes it. */
    suspend fun setPin(
        userId: UserId,
        pin: String?,
    ) {
        core.http
            .put("/api/household/profiles/${userId.value}/pin") {
                contentType(ContentType.Application.Json)
                setBody(PinBody(pin))
            }.orThrow()
        if (userId != core.sessionManager.fetchUser()?.id) return
        // Whoever has just chosen it doesn't have to enter it.
        if (core.sessionManager.fetchGate().isOpen) core.sessionManager.pass(userId)
        if (refreshKnown(REFRESH_TIMEOUT) && pin != null) core.sessionManager.householdStore.remember(userId, pin)
    }

    suspend fun deleteProfile(userId: UserId) {
        val response = core.http.delete("/api/household/profiles/${userId.value}")
        if (response.status != NotFound) response.orThrow()
    }

    /** Only for profiles that the user manages, like the changes of it. */
    suspend fun getViewingTime(userId: UserId): ViewingTime = core.http.get(viewingTimePath(userId)).bodyOrThrow()

    suspend fun setViewingLimits(
        userId: UserId,
        limits: ViewingLimits,
    ): ViewingTime =
        core.http
            .put(viewingTimePath(userId)) {
                contentType(ContentType.Application.Json)
                setBody(limits)
            }.bodyOrThrow()

    /** Let the profile watch longer today, also outside of its usual hours. */
    suspend fun addViewingTime(
        userId: UserId,
        minutes: Int,
    ): ViewingTime =
        core.http
            .post("${viewingTimePath(userId)}/extra") {
                contentType(ContentType.Application.Json)
                setBody(ExtraViewingTimeBody(minutes))
            }.bodyOrThrow()

    private fun viewingTimePath(userId: UserId) = "/api/household/profiles/${userId.value}/viewing-time"

    /** The session before ends on the server, so this is finished even when the caller is cancelled. */
    suspend fun switchProfile(
        userId: UserId,
        pin: String?,
    ): SwitchProfileResult =
        withContext(NonCancellable) {
            core.sessionManager.replacing { requestSwitch(userId, pin) }
        }

    private suspend fun requestSwitch(
        userId: UserId,
        pin: String?,
    ): SwitchProfileResult {
        val sentToken = core.sessionManager.fetchToken()
        val response = core.http.post("/api/household/switch") {
            contentType(ContentType.Application.Json)
            setBody(SwitchProfileBody(userId, pin))
        }
        return when (response.status) {
            Forbidden -> {
                SwitchProfileResult.WrongPin
            }

            Conflict -> {
                SwitchProfileResult.PinRequired
            }

            PreconditionFailed -> {
                SwitchProfileResult.OwnPinRequired
            }

            NotFound -> {
                SwitchProfileResult.NotFound
            }

            TooManyRequests -> {
                SwitchProfileResult.TooManyAttempts(response.retryAfter)
            }

            else -> {
                val next = response.bodyOrThrow<SwitchProfileResponse>()
                // Someone who logged out meanwhile stays logged out.
                if (core.sessionManager.fetchToken() == sentToken) {
                    core.sessionManager.householdStore.moveTo(next.user.id)
                    core.sessionManager.replace(next.token, next.user, next.permissions)
                    if (pin != null) core.sessionManager.householdStore.remember(next.user.id, pin)
                }
                SwitchProfileResult.Switched
            }
        }
    }

    private companion object {
        const val REQUESTS = "/api/household/requests"
        const val PRIVACY = "/api/household/privacy"
    }
}
