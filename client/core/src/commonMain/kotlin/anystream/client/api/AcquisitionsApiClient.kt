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
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.DownloadClientId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.QualityProfileId
import anystream.models.RecycledFileId
import anystream.models.ReleaseSearchId
import anystream.models.api.AcquisitionDetails
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionFilesResponse
import anystream.models.api.AcquisitionHistoryResponse
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AddAcquisitionBody
import anystream.models.api.AddWantedBody
import anystream.models.api.AssignFilesBody
import anystream.models.api.BlockedReleasesResponse
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FileAssignment
import anystream.models.api.FileNamePreviewBody
import anystream.models.api.FileNamePreviewResponse
import anystream.models.api.LibraryImportSettings
import anystream.models.api.LibraryImportsResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.Notification
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.RecycledFileInfo
import anystream.models.api.RecycledFilesResponse
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchableProvider
import anystream.models.api.SearchableProvidersResponse
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedLookupResponse
import anystream.models.api.WantedLookupResult
import anystream.models.api.WantedTitleInfo
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.SerializationException

/** The server could be asked, but it wasn't possible. */
class AcquisitionsException(
    /** Null when only newer servers know it. */
    val problem: AcquisitionProblem?,
    /** Set when the download client is the reason. */
    val clientProblem: ClientDownloadsProblem? = null,
    /** Set when a site that was searched is the reason. */
    val providerProblem: ProviderProblem? = null,
) : Exception("Download: ${clientProblem ?: providerProblem ?: problem}")

/**
 * What the server downloads for its libraries. [ServerDownloadsApiClient] has everything in the download clients instead.
 *
 * All functions throw an [AcquisitionsException] when the server knows why something isn't possible.
 */
class AcquisitionsApiClient(
    private val core: AnyStreamApiCore,
    notifications: Flow<Notification> = emptyFlow(),
) {
    /** Emits once at the start, after each change and after a new connection. */
    val changes: Flow<Unit> = notifications
        .filter { it is Notification.AcquisitionsChanged || it is Notification.SessionReady || it is Notification.ResyncRequired }
        .map { }
        .onStart { emit(Unit) }

    /** @param states null for all that aren't finished. */
    suspend fun getQueue(states: Set<AcquisitionState>? = null): AcquisitionsResponse =
        core.http
            .get(ACQUISITIONS) { states?.let { parameter("state", it.joinToString(",") { state -> state.name }) } }
            .checked()
            .body()

    suspend fun getDetails(id: AcquisitionId): AcquisitionDetails =
        core.http
            .get("$ACQUISITIONS/$id")
            .checked()
            .body()

    suspend fun add(body: AddAcquisitionBody): AcquisitionInfo =
        core.http
            .post(ACQUISITIONS) { jsonBody(body) }
            .checked()
            .body()

    /** Imports a download that is in a client already. The client chooses its [id], so it can have any character. */
    suspend fun assignDownload(
        clientId: DownloadClientId,
        id: String,
        target: AcquisitionTarget,
    ): AcquisitionInfo =
        core.http
            .post("/api/client-downloads/$clientId/${id.encodeURLPathPart()}/import") { jsonBody(target) }
            .checked()
            .body()

    suspend fun pause(id: AcquisitionId) {
        core.http.post("$ACQUISITIONS/$id/pause").checked()
    }

    suspend fun resume(id: AcquisitionId) {
        core.http.post("$ACQUISITIONS/$id/resume").checked()
    }

    /** @param replacesFile whether a file that is in the way moves into the recycle bin. */
    suspend fun retry(
        id: AcquisitionId,
        replacesFile: Boolean = false,
    ) {
        core.http.post("$ACQUISITIONS/$id/retry") { parameter("replace", replacesFile) }.checked()
    }

    /**
     * @param withFiles also deletes what was downloaded, but nothing in the library.
     * @param block whether the release isn't downloaded again.
     */
    suspend fun remove(
        id: AcquisitionId,
        withFiles: Boolean = false,
        block: Boolean = false,
    ) {
        core.http
            .delete("$ACQUISITIONS/$id") {
                parameter("withFiles", withFiles)
                parameter("block", block)
            }.checked()
    }

    suspend fun getFiles(id: AcquisitionId): AcquisitionFilesResponse =
        core.http
            .get("$ACQUISITIONS/$id/files")
            .checked()
            .body()

    suspend fun assignFiles(
        id: AcquisitionId,
        files: List<FileAssignment>,
    ): AcquisitionFilesResponse =
        core.http
            .put("$ACQUISITIONS/$id/files") { jsonBody(AssignFilesBody(files)) }
            .checked()
            .body()

    /** Those that the user can choose for a download. */
    suspend fun getLibraries(): List<DownloadLibrary> =
        core.http
            .get("$ACQUISITIONS/libraries")
            .checked()
            .body<DownloadLibrariesResponse>()
            .libraries

    /**
     * @param metadataId of a movie, show, season or episode, null for all.
     * @param cursor from the page before.
     */
    suspend fun getHistory(
        metadataId: MetadataId? = null,
        cursor: String? = null,
    ): AcquisitionHistoryResponse =
        core.http
            .get("$ACQUISITIONS/history") {
                parameter("metadataId", metadataId?.value)
                parameter("cursor", cursor)
            }.checked()
            .body()

    /** Files that were replaced and can still be restored. */
    suspend fun getRecycled(): List<RecycledFileInfo> =
        core.http
            .get("$ACQUISITIONS/recycled")
            .checked()
            .body<RecycledFilesResponse>()
            .files

    suspend fun restore(id: RecycledFileId) {
        core.http.post("$ACQUISITIONS/recycled/$id/restore").checked()
    }

    suspend fun getBlocked(cursor: String? = null): BlockedReleasesResponse =
        core.http
            .get(BLOCKED) { parameter("cursor", cursor) }
            .checked()
            .body()

    suspend fun unblock(id: Int) {
        core.http.delete("$BLOCKED/$id").checked()
    }

    /** The sites that can be searched. */
    suspend fun getSearchableProviders(): List<SearchableProvider> =
        core.http
            .get("$RELEASES/providers")
            .checked()
            .body<SearchableProvidersResponse>()
            .providers

    /** Returns at once, the results come with [getSearch]. */
    suspend fun startSearch(body: SearchReleasesBody): ReleaseSearchInfo =
        core.http
            .post(SEARCHES) { jsonBody(body) }
            .checked()
            .body()

    /** With all results until now. */
    suspend fun getSearch(id: ReleaseSearchId): ReleaseSearchInfo =
        core.http
            .get("$SEARCHES/$id")
            .checked()
            .body()

    /** Stops it and forgets its results. */
    suspend fun cancelSearch(id: ReleaseSearchId) {
        core.http.delete("$SEARCHES/$id").checked()
    }

    suspend fun downloadRelease(
        id: ReleaseSearchId,
        body: DownloadReleaseBody,
    ): AcquisitionInfo =
        core.http
            .post("$SEARCHES/$id/download") { jsonBody(body) }
            .checked()
            .body()

    suspend fun getQualityProfiles(): List<QualityProfileInfo> =
        core.http
            .get("/api/quality-profiles")
            .checked()
            .body<QualityProfilesResponse>()
            .profiles

    /** New versions of titles get it, unless another one is chosen. */
    suspend fun setDefaultQualityProfile(id: QualityProfileId) {
        core.http.put("/api/quality-profiles/$id/default").checked()
    }

    /** Searches the metadata provider, also for titles that the server doesn't have. */
    suspend fun lookUp(
        query: String,
        kind: MediaKind,
    ): List<WantedLookupResult> =
        core.http
            .get("$WANTED/lookup") {
                parameter("query", query)
                parameter("kind", kind.name)
            }.checked()
            .body<WantedLookupResponse>()
            .results

    /**
     * The page of a title that the server may not have, for a [WantedLookupResult.remoteId]. Its ids are those of the provider then,
     * and its pictures are in the extras.
     */
    suspend fun getTitlePage(remoteId: String): MediaLookupResponse =
        core.http
            .get("$WANTED/lookup/${remoteId.encodeURLPathPart()}")
            .checked()
            .body()

    /** Null when the title isn't wanted. */
    suspend fun getWanted(metadataId: MetadataId): WantedTitleInfo? {
        val response = core.http.get("$WANTED/$metadataId")
        return if (response.status == HttpStatusCode.NotFound) null else response.checked().body<WantedTitleInfo>()
    }

    suspend fun addWanted(body: AddWantedBody): WantedTitleInfo =
        core.http
            .post(WANTED) { jsonBody(body) }
            .checked()
            .body()

    suspend fun updateWanted(
        metadataId: MetadataId,
        body: UpdateWantedBody,
    ): WantedTitleInfo =
        core.http
            .put("$WANTED/$metadataId") { jsonBody(body) }
            .checked()
            .body()

    /** Its files and downloads stay. */
    suspend fun removeWanted(metadataId: MetadataId) {
        core.http.delete("$WANTED/$metadataId").checked()
    }

    suspend fun getLibraryImports(): LibraryImportsResponse =
        core.http
            .get(IMPORTS)
            .checked()
            .body()

    /** Null when it was saved, else why not. */
    suspend fun saveLibraryImport(
        id: LibraryId,
        settings: LibraryImportSettings,
    ): FileNamePreviewResponse? {
        val response = core.http.put("$IMPORTS/$id") { jsonBody(settings) }
        if (response.status == HttpStatusCode.BadRequest) return response.body<FileNamePreviewResponse>()
        response.checked()
        return null
    }

    /** Nothing is imported into the library anymore. */
    suspend fun deleteLibraryImport(id: LibraryId) {
        core.http.delete("$IMPORTS/$id").checked()
    }

    suspend fun previewNames(body: FileNamePreviewBody): FileNamePreviewResponse =
        core.http
            .post("$IMPORTS/preview") { jsonBody(body) }
            .checked()
            .body()

    private inline fun <reified T : Any> HttpRequestBuilder.jsonBody(body: T) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun HttpResponse.checked(): HttpResponse {
        if (status.isSuccess()) return this
        val answer = bodyAsText()
        val error = try {
            json.decodeFromString<AcquisitionError>(answer)
        } catch (_: SerializationException) {
            null
        }
        if (error != null) throw AcquisitionsException(error.problem, error.clientProblem, error.providerProblem)
        orThrow()
        return this
    }

    private companion object {
        const val ACQUISITIONS = "/api/acquisitions"
        const val BLOCKED = "/api/blocked-releases"
        const val RELEASES = "/api/releases"
        const val SEARCHES = "$RELEASES/searches"
        const val WANTED = "/api/wanted"
        const val IMPORTS = "/api/library-imports"
    }
}
