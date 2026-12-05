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

import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PrepareVersionsBody
import anystream.models.api.PrepareVersionsResponse
import anystream.models.api.PreparedVersionsResponse
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** Versions that are converted in advance, for those who manage the library. */
class PreparedVersionsApiClient(
    private val core: AnyStreamApiCore,
) {
    /** @param metadataId a show and a season stand for their episodes. */
    suspend fun list(
        metadataId: MetadataId? = null,
        state: PreparedVersionState? = null,
        offset: Int = 0,
        limit: Int,
    ): PreparedVersionsResponse =
        core.http
            .get("/api/prepared-versions") {
                parameter("metadataId", metadataId)
                parameter("state", state?.name)
                parameter("offset", offset)
                parameter("limit", limit)
            }.bodyOrThrow()

    /** Returns how many versions are new. */
    suspend fun order(
        quality: VideoQuality,
        metadataId: MetadataId,
    ): Int = order(PrepareVersionsBody(quality, metadataId = metadataId))

    /** Orders everything of a library that the user hasn't watched. Returns how many versions are new. */
    suspend fun orderUnwatched(
        quality: VideoQuality,
        libraryId: LibraryId,
    ): Int = order(PrepareVersionsBody(quality, libraryId = libraryId))

    private suspend fun order(body: PrepareVersionsBody): Int =
        core.http
            .post("/api/prepared-versions") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.bodyOrThrow<PrepareVersionsResponse>()
            .added

    suspend fun retry(id: Int) {
        core.http.post("/api/prepared-versions/$id/retry").orThrow()
    }

    /** Also cancels it when it isn't ready. */
    suspend fun delete(id: Int) {
        core.http.delete("/api/prepared-versions/$id").orThrow()
    }

    suspend fun deleteAll(state: PreparedVersionState) {
        core.http.delete("/api/prepared-versions") { parameter("state", state.name) }.orThrow()
    }
}
