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

import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.MetadataId
import anystream.models.api.CollectionBody
import anystream.models.api.CollectionResponse
import anystream.models.api.MoveCollectionItemBody
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** Collections of movies and shows, changing them needs the permission to manage the libraries. */
class CollectionsApiClient(
    private val core: AnyStreamApiCore,
) {
    /** @param libraryId only those with titles of this library. */
    fun list(
        libraryId: LibraryId? = null,
        type: CollectionType? = null,
    ): CachedRequest<List<MediaCollection>> =
        core.cache.request(COLLECTIONS_PATH, key = "$COLLECTIONS_PATH?${libraryId?.value}&${type?.name}") {
            parameter("libraryId", libraryId?.value)
            parameter("type", type?.name)
        }

    suspend fun get(
        id: CollectionId,
        offset: Int,
        limit: Int,
    ): CollectionResponse =
        core.http
            .get("/api/collections/$id") {
                parameter("offset", offset)
                parameter("limit", limit)
            }.bodyOrThrow()

    suspend fun create(body: CollectionBody): MediaCollection = changing { core.http.post("/api/collections") { json(body) }.bodyOrThrow() }

    suspend fun change(
        id: CollectionId,
        name: String,
        description: String?,
    ) {
        changing { core.http.put("/api/collections/$id") { json(CollectionBody(name, description)) }.orThrow() }
    }

    suspend fun delete(id: CollectionId) {
        changing { core.http.delete("/api/collections/$id").orThrow() }
    }

    suspend fun add(
        id: CollectionId,
        titleId: MetadataId,
    ) {
        changing { core.http.put("/api/collections/$id/items/$titleId").orThrow() }
    }

    suspend fun remove(
        id: CollectionId,
        titleId: MetadataId,
    ) {
        changing { core.http.delete("/api/collections/$id/items/$titleId").orThrow() }
    }

    /** @param before the title that then follows, null to move it to the end. */
    suspend fun move(
        id: CollectionId,
        titleId: MetadataId,
        before: MetadataId?,
    ) {
        changing {
            core.http.put("/api/collections/$id/items/$titleId/position") { json(MoveCollectionItemBody(before)) }.orThrow()
        }
    }

    private inline fun <T> changing(change: () -> T): T = core.cache.changing(COLLECTIONS_PATH, change = change)

    private inline fun <reified T> HttpRequestBuilder.json(body: T) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }
}
