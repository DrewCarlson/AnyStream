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

import anystream.models.api.TwoStepCodeBody
import anystream.models.api.TwoStepPasswordBody
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepResult
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
import io.ktor.http.contentType
import io.ktor.http.isSuccess

/** Codes that the user enters after their password. */
class TwoStepApiClient(
    private val core: AnyStreamApiCore,
) {
    /** Null when the server is too old to have it. */
    suspend fun getStatus(): TwoStepStatus? {
        val response = core.http.get("/api/two-step")
        // A server that doesn't know the address answers with the web client, if it has one.
        val isWebPage = response.status.isSuccess() && response.contentType()?.match(ContentType.Application.Json) != true
        return if (response.status == NotFound || isWebPage) null else response.bodyOrThrow()
    }

    /** Nothing changes until [confirmSetup]. */
    suspend fun startSetup(password: String): TwoStepResult<TwoStepSetup> =
        change("setup", TwoStepPasswordBody(password)) { it.bodyOrThrow<TwoStepSetup>() }

    suspend fun confirmSetup(code: String): TwoStepResult<TwoStepRecoveryCodes> =
        change("confirm", TwoStepCodeBody(code)) { it.bodyOrThrow<TwoStepRecoveryCodes>() }

    /** The ones from before no longer work. */
    suspend fun replaceRecoveryCodes(password: String): TwoStepResult<TwoStepRecoveryCodes> =
        change("recovery-codes", TwoStepPasswordBody(password)) { it.bodyOrThrow<TwoStepRecoveryCodes>() }

    suspend fun disable(password: String): TwoStepResult<Unit> = change("disable", TwoStepPasswordBody(password)) { it.orThrow() }

    private suspend inline fun <reified B : Any, T> change(
        action: String,
        body: B,
        read: (HttpResponse) -> T,
    ): TwoStepResult<T> {
        val response = core.http.post("/api/two-step/$action") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        return when (response.status) {
            Conflict, TooManyRequests -> TwoStepResult.Refused(response.body())
            else -> TwoStepResult.Done(read(response))
        }
    }
}
