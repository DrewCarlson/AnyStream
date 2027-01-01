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

import anystream.models.api.RenameRequest
import anystream.models.api.RenameResponse
import anystream.models.api.RenameScope
import anystream.models.api.RenameToken
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

private const val RENAMES = "/api/library/renames"

class RenameApiClient(
    private val core: AnyStreamApiCore,
) {
    private suspend inline fun <reified T> send(
        action: String,
        request: T,
    ): RenameResponse =
        core.http
            .post("$RENAMES/$action") {
                contentType(ContentType.Application.Json)
                setBody(request)
            }.bodyOrThrow()

    suspend fun start(scope: RenameScope) = send("plans", scope)

    suspend fun page(request: RenameRequest) = send("page", request)

    suspend fun review(request: RenameRequest) = send("review", request)

    suspend fun changes(
        token: String,
        offset: Int,
    ) = send("changes", RenameToken(token, offset))

    suspend fun apply(token: String) = send("apply", RenameToken(token))

    suspend fun status(token: String) = send("status", RenameToken(token))

    suspend fun stop(token: String) = send("stop", RenameToken(token))

    suspend fun undo(token: String) = send("undo", RenameToken(token))

    suspend fun history(): RenameResponse = core.http.get("$RENAMES/history").bodyOrThrow()
}
