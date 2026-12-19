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

import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleLoginResult
import anystream.models.api.ScrobbleLoginState
import anystream.models.api.ScrobbleService
import anystream.models.api.ScrobbleTokenBody
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

private const val SCROBBLING = "/api/scrobbling"

/** Accounts of the current user at other services. Older servers answer it with the web client. */
class ScrobblingApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun getConnections(): List<ScrobbleConnection> = core.http.get(SCROBBLING).bodyOrThrow()

    /** For services with [ScrobbleService.needsToken]. */
    suspend fun connect(
        service: ScrobbleService,
        token: String,
    ) {
        core.http
            .put("$SCROBBLING/$service") {
                contentType(ContentType.Application.Json)
                setBody(ScrobbleTokenBody(token))
            }.orThrow()
    }

    /** For all other services. */
    suspend fun startLogin(service: ScrobbleService): ScrobbleLogin = core.http.post("$SCROBBLING/$service/login").bodyOrThrow()

    suspend fun checkLogin(
        service: ScrobbleService,
        id: String,
    ): ScrobbleLoginState =
        core.http
            .post("$SCROBBLING/$service/login/$id")
            .bodyOrThrow<ScrobbleLoginResult>()
            .state

    suspend fun disconnect(service: ScrobbleService) {
        core.http.delete("$SCROBBLING/$service").orThrow()
    }
}
