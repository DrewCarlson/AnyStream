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
import anystream.models.api.StorageFile
import anystream.models.api.StorageFilesBody
import anystream.models.api.StorageFilesResponse
import anystream.models.api.StorageOverview
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import anystream.models.api.StorageTitles
import anystream.models.api.StorageVersionsResponse
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** What takes space on the server, for those who manage the libraries. */
class StorageApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun overview(): StorageOverview = core.http.get("/api/storage").bodyOrThrow()

    /** The largest movies and shows, with [unwatchedDays] only those that nobody watched for so long. */
    suspend fun titles(
        libraryId: LibraryId? = null,
        unwatchedDays: Int? = null,
        offset: Int = 0,
        limit: Int,
    ): StorageTitles =
        core.http
            .get("/api/storage/titles") {
                parameter("libraryId", libraryId)
                parameter("unwatchedDays", unwatchedDays)
                parameter("offset", offset)
                parameter("limit", limit)
            }.bodyOrThrow()

    /** The movies and episodes with several videos. */
    suspend fun versions(
        libraryId: LibraryId? = null,
        offset: Int = 0,
        limit: Int,
    ): StorageVersionsResponse =
        core.http
            .get("/api/storage/versions") {
                parameter("libraryId", libraryId)
                parameter("offset", offset)
                parameter("limit", limit)
            }.bodyOrThrow()

    /** The videos that belong to [titleIds], with [libraryId] only those in this library. */
    suspend fun files(
        titleIds: List<MetadataId>,
        libraryId: LibraryId? = null,
    ): List<StorageFile> =
        core.http
            .post("/api/storage/files") {
                contentType(ContentType.Application.Json)
                setBody(StorageFilesBody(titleIds, libraryId))
            }.bodyOrThrow<StorageFilesResponse>()
            .files

    /** Removes videos from the library, and from the disk with [StorageRemovalBody.deleteFiles]. */
    suspend fun remove(body: StorageRemovalBody): StorageRemovalResponse =
        core.http
            .post("/api/storage/remove") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.bodyOrThrow()

    /** Deletes what was converted for downloads. Devices that still want theirs order it again. */
    suspend fun deleteDownloads() {
        core.http.delete("/api/storage/downloads").orThrow()
    }

    suspend fun deletePreviews() {
        core.http.delete("/api/storage/previews").orThrow()
    }
}
