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

import anystream.models.api.ImportRequest
import anystream.models.api.ImportServer
import anystream.models.api.ImportSource
import anystream.models.api.ImportStatus
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.contentType

private const val IMPORT = "/api/admin/import"

/** Takes over what users did on a Plex or Jellyfin server, only for administrators. */
class ImportApiClient(
    private val core: AnyStreamApiCore,
) {
    /** The users and libraries of the other server. */
    suspend fun connect(source: ImportSource): ImportServer =
        core.http
            .post("$IMPORT/connect") {
                contentType(ContentType.Application.Json)
                setBody(source)
            }.bodyOrThrow()

    /** @return false when another import is running. */
    suspend fun start(request: ImportRequest): Boolean {
        val response = core.http.post(IMPORT) {
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        if (response.status == Conflict) return false
        response.orThrow()
        return true
    }

    /** Null when nothing was imported since the server started. */
    suspend fun getStatus(): ImportStatus? {
        val response = core.http.get(IMPORT)
        return if (response.status == NoContent) null else response.bodyOrThrow()
    }

    suspend fun cancel() = core.http.delete(IMPORT).orThrow()
}
