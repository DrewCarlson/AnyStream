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

import anystream.client.json
import anystream.models.UserId
import anystream.models.api.AddAccountBody
import anystream.models.api.ExtraViewingTimeBody
import anystream.models.api.HouseholdError
import anystream.models.api.PinBody
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.SwitchProfileBody
import anystream.models.api.SwitchProfileResponse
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
}

sealed class AddProfileResult {
    data class Added(
        val profile: Profile,
    ) : AddProfileResult()

    data class Refused(
        val error: HouseholdError,
    ) : AddProfileResult()
}

/** The people who share this device. */
class HouseholdApiClient(
    private val core: AnyStreamApiCore,
) {
    /** Everyone who this device can switch to, or null when the server is too old to have some. */
    suspend fun getProfiles(): List<Profile>? {
        val response = core.http.get("/api/household/profiles")
        // A server that doesn't know the address answers with the web client, if it has one.
        val isWebPage = response.status.isSuccess() && response.contentType()?.match(ContentType.Application.Json) != true
        if (response.status == NotFound || isWebPage) return null
        val profiles = response.bodyOrThrow<List<Profile>>()
        profiles.forEach { core.sessionManager.updateUser(it.user) }
        return profiles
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
                SwitchProfileResult.TooManyAttempts((response.headers[HttpHeaders.RetryAfter]?.toIntOrNull() ?: 60).seconds)
            }

            else -> {
                val next = response.bodyOrThrow<SwitchProfileResponse>()
                // Someone who logged out meanwhile stays logged out.
                if (core.sessionManager.fetchToken() == sentToken) {
                    core.sessionManager.replace(next.token, next.user, next.permissions)
                }
                SwitchProfileResult.Switched
            }
        }
    }
}
