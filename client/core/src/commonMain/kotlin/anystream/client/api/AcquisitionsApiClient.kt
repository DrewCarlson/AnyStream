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
import anystream.models.Refusal
import anystream.models.ReleaseSearchId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionDetails
import anystream.models.api.AcquisitionEpisode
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
import anystream.models.api.ChooseFileBody
import anystream.models.api.ChooseFileConflict
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FileAssignment
import anystream.models.api.FileInTheWay
import anystream.models.api.FileNamePreviewBody
import anystream.models.api.FileNamePreviewResponse
import anystream.models.api.FilesInTheWay
import anystream.models.api.FoundRelease
import anystream.models.api.ImportDownloadBody
import anystream.models.api.LibraryImportSettings
import anystream.models.api.LibraryImportsResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MonitoringPreview
import anystream.models.api.Notification
import anystream.models.api.PresentFileInfo
import anystream.models.api.PresentFilesBody
import anystream.models.api.PresentFilesResponse
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.RecycledFileInfo
import anystream.models.api.RecycledFilesResponse
import anystream.models.api.RefusedRelease
import anystream.models.api.ReleaseFileChoice
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.RequestError
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchWantedBody
import anystream.models.api.SearchableProvider
import anystream.models.api.SearchableProvidersResponse
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateNamesakeBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedEpisodesResponse
import anystream.models.api.WantedListResponse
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
    /** Set when something speaks against a release that was suggested. */
    val refusal: Refusal? = null,
    /** Set when something speaks against a release that a person has chosen. */
    val refused: RefusedRelease? = null,
) : Exception("Download: ${clientProblem ?: providerProblem ?: problem}")

/** Nothing is downloaded yet, as a person has to choose one of the files of the release. */
class ReleaseFileChoiceException(
    val choice: ReleaseFileChoice,
) : Exception("The release has ${choice.files.size} files to choose from")

/** Nothing was changed, because something else would be searched by now than a person has seen before. */
class MonitoringPreviewException(
    val preview: MonitoringPreview,
) : Exception("The preview of the downloads is outdated")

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
            .checkAcquisition()
            .body()

    suspend fun getDetails(id: AcquisitionId): AcquisitionDetails =
        core.http
            .get("$ACQUISITIONS/$id")
            .checkAcquisition()
            .body()

    suspend fun add(body: AddAcquisitionBody): AcquisitionInfo =
        core.http
            .post(ACQUISITIONS) { jsonBody(body) }
            .checkAcquisition()
            .body()

    /** What a download for the [target] could replace, to be shown before [add] or [assignDownload]. */
    suspend fun getPresentFiles(
        target: AcquisitionTarget,
        releaseTitle: String?,
    ): List<PresentFileInfo> =
        core.http
            .post("$ACQUISITIONS/present-files") { jsonBody(PresentFilesBody(target, releaseTitle)) }
            .checkAcquisition()
            .body<PresentFilesResponse>()
            .files

    /** Imports a download that is in a client already. The client chooses its [id], so it can have any character. */
    suspend fun assignDownload(
        clientId: DownloadClientId,
        id: String,
        body: ImportDownloadBody,
    ): AcquisitionInfo =
        core.http
            .post("/api/client-downloads/$clientId/${id.encodeURLPathPart()}/import") { jsonBody(body) }
            .checkAcquisition()
            .body()

    suspend fun pause(id: AcquisitionId) {
        core.http.post("$ACQUISITIONS/$id/pause").checkAcquisition()
    }

    suspend fun resume(id: AcquisitionId) {
        core.http.post("$ACQUISITIONS/$id/resume").checkAcquisition()
    }

    suspend fun retry(id: AcquisitionId) {
        core.http.post("$ACQUISITIONS/$id/retry").checkAcquisition()
    }

    /** The files that have the places of downloaded ones, as they are now. */
    suspend fun getFilesInTheWay(id: AcquisitionId): List<FileInTheWay> =
        core.http
            .get("$ACQUISITIONS/$id/files-in-the-way")
            .checkAcquisition()
            .body<FilesInTheWay>()
            .files

    /**
     * Moves the [files] into the recycle bin, so that the import can go on. Fails with [AcquisitionProblem.FILES_CHANGED] when they
     * aren't those that are there.
     */
    suspend fun replaceFiles(
        id: AcquisitionId,
        files: List<FileInTheWay>,
    ) {
        core.http.post("$ACQUISITIONS/$id/replace") { jsonBody(FilesInTheWay(files)) }.checkAcquisition()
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
            }.checkAcquisition()
    }

    suspend fun getFiles(id: AcquisitionId): AcquisitionFilesResponse =
        core.http
            .get("$ACQUISITIONS/$id/files")
            .checkAcquisition()
            .body()

    suspend fun assignFiles(
        id: AcquisitionId,
        files: List<FileAssignment>,
    ): AcquisitionFilesResponse =
        core.http
            .put("$ACQUISITIONS/$id/files") { jsonBody(AssignFilesBody(files)) }
            .checkAcquisition()
            .body()

    /** Those that the user can choose for a download. */
    suspend fun getLibraries(): List<DownloadLibrary> =
        core.http
            .get("$ACQUISITIONS/libraries")
            .checkAcquisition()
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
            }.checkAcquisition()
            .body()

    /** Files that were replaced and can still be restored. */
    suspend fun getRecycled(): List<RecycledFileInfo> =
        core.http
            .get("$ACQUISITIONS/recycled")
            .checkAcquisition()
            .body<RecycledFilesResponse>()
            .files

    /** The file that has to make room for a replaced one, unless the server has added it itself. */
    suspend fun getFilesInTheWay(id: RecycledFileId): List<FileInTheWay> =
        core.http
            .get("$ACQUISITIONS/recycled/$id/files-in-the-way")
            .checkAcquisition()
            .body<FilesInTheWay>()
            .files

    /**
     * @param files what a person agreed to move into the recycle bin for it. Fails with [AcquisitionProblem.FILES_CHANGED] when
     *   others are there.
     */
    suspend fun restore(
        id: RecycledFileId,
        files: List<FileInTheWay> = emptyList(),
    ) {
        core.http.post("$ACQUISITIONS/recycled/$id/restore") { jsonBody(FilesInTheWay(files)) }.checkAcquisition()
    }

    suspend fun getBlocked(cursor: String? = null): BlockedReleasesResponse =
        core.http
            .get(BLOCKED) { parameter("cursor", cursor) }
            .checkAcquisition()
            .body()

    suspend fun unblock(id: Int) {
        core.http.delete("$BLOCKED/$id").checkAcquisition()
    }

    /** The sites that can be searched. */
    suspend fun getSearchableProviders(): List<SearchableProvider> =
        core.http
            .get("$RELEASES/providers")
            .checkAcquisition()
            .body<SearchableProvidersResponse>()
            .providers

    /** Returns at once, the results come with [getSearch]. */
    suspend fun startSearch(body: SearchReleasesBody): ReleaseSearchInfo =
        core.http
            .post(SEARCHES) { jsonBody(body) }
            .checkAcquisition()
            .body()

    /** With all results until now. */
    suspend fun getSearch(id: ReleaseSearchId): ReleaseSearchInfo =
        core.http
            .get("$SEARCHES/$id")
            .checkAcquisition()
            .body()

    /** Stops it and forgets its results. */
    suspend fun cancelSearch(id: ReleaseSearchId) {
        core.http.delete("$SEARCHES/$id").checkAcquisition()
    }

    /**
     * Throws a [RequestsException] when somebody has decided about [DownloadReleaseBody.requestIds] meanwhile, and a
     * [ReleaseFileChoiceException] when it needs a [DownloadReleaseBody.fileId].
     */
    suspend fun downloadRelease(
        id: ReleaseSearchId,
        body: DownloadReleaseBody,
    ): AcquisitionInfo {
        val response = core.http.post("$SEARCHES/$id/download") { jsonBody(body) }
        response.checkFiles()
        if (body.requestIds.isNotEmpty() && !response.status.isSuccess()) response.checkRequestIds()
        return response.checkAcquisition().body()
    }

    suspend fun getQualityProfiles(): List<QualityProfileInfo> =
        core.http
            .get("/api/quality-profiles")
            .checkAcquisition()
            .body<QualityProfilesResponse>()
            .profiles

    /** New versions of titles get it, unless another one is chosen. */
    suspend fun setDefaultQualityProfile(id: QualityProfileId) {
        core.http.put("/api/quality-profiles/$id/default").checkAcquisition()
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
            }.checkAcquisition()
            .body<WantedLookupResponse>()
            .results

    /**
     * The page of a title that the server may not have, for a [WantedLookupResult.remoteId]. Its ids are those of the provider then,
     * and its pictures are in the extras.
     */
    suspend fun getTitlePage(remoteId: String): MediaLookupResponse =
        core.http
            .get("$WANTED/lookup/${remoteId.encodeURLPathPart()}")
            .checkAcquisition()
            .body()

    /** Null when the title isn't wanted. */
    suspend fun getWanted(metadataId: MetadataId): WantedTitleInfo? {
        val response = core.http.get("$WANTED/$metadataId")
        return if (response.status == HttpStatusCode.NotFound) null else response.checkAcquisition().body<WantedTitleInfo>()
    }

    /** Throws a [MonitoringPreviewException] when [AddWantedBody.expected] is outdated. */
    suspend fun addWanted(body: AddWantedBody): WantedTitleInfo =
        core.http
            .post(WANTED) { jsonBody(body) }
            .checkMonitoring()
            .body()

    /** What [addWanted] would mean, also for a title that the server doesn't have. Doesn't add anything. */
    suspend fun previewWanted(body: AddWantedBody): MonitoringPreview =
        core.http
            .post("$WANTED/preview") { jsonBody(body) }
            .checkAcquisition()
            .body()

    /** Throws a [MonitoringPreviewException] when [UpdateWantedBody.expected] is outdated. */
    suspend fun updateWanted(
        metadataId: MetadataId,
        body: UpdateWantedBody,
    ): WantedTitleInfo =
        core.http
            .put("$WANTED/$metadataId") { jsonBody(body) }
            .checkMonitoring()
            .body()

    /** What [updateWanted] would mean. */
    suspend fun previewUpdate(
        metadataId: MetadataId,
        body: UpdateWantedBody,
    ): MonitoringPreview =
        core.http
            .post("$WANTED/$metadataId/preview") { jsonBody(body) }
            .checkAcquisition()
            .body()

    /** Its files and downloads stay. */
    suspend fun removeWanted(metadataId: MetadataId) {
        core.http.delete("$WANTED/$metadataId").checkAcquisition()
    }

    /**
     * What the server looks for or has found. A show is one item.
     *
     * @param state null for all.
     * @param kind null for movies and shows.
     * @param cursor from the page before.
     */
    suspend fun getWantedList(
        state: WantedState? = null,
        cursor: String? = null,
        kind: MediaKind? = null,
    ): WantedListResponse =
        core.http
            .get(WANTED) {
                parameter("state", state?.name)
                parameter("kind", kind?.name)
                parameter("cursor", cursor)
            }.checkAcquisition()
            .body()

    /**
     * The episodes of a show in one version.
     *
     * @param state null for all.
     * @param season null for all.
     * @param cursor from the page before.
     */
    suspend fun getWantedEpisodes(
        metadataId: MetadataId,
        versionId: WantedVersionId,
        state: WantedState? = null,
        season: Int? = null,
        cursor: String? = null,
    ): WantedEpisodesResponse =
        core.http
            .get("$WANTED/$metadataId/episodes") {
                parameter("versionId", versionId.value)
                parameter("state", state?.name)
                parameter("season", season)
                parameter("cursor", cursor)
            }.checkAcquisition()
            .body()

    /**
     * Chooses seasons and episodes that differ from the rule of their show. Throws a [MonitoringPreviewException] when
     * [UpdateEpisodesBody.expected] is outdated.
     */
    suspend fun updateEpisodes(
        metadataId: MetadataId,
        body: UpdateEpisodesBody,
    ) {
        core.http.put("$WANTED/$metadataId/episodes") { jsonBody(body) }.checkMonitoring()
    }

    /** What [updateEpisodes] would mean. */
    suspend fun previewEpisodes(
        metadataId: MetadataId,
        body: UpdateEpisodesBody,
    ): MonitoringPreview =
        core.http
            .post("$WANTED/$metadataId/episodes/preview") { jsonBody(body) }
            .checkAcquisition()
            .body()

    /** Answers whether releases of a show need more than its name, because another one is called the same. */
    suspend fun setNamesake(
        metadataId: MetadataId,
        hasNamesake: Boolean,
    ) {
        core.http.put("$WANTED/$metadataId/name") { jsonBody(UpdateNamesakeBody(hasNamesake)) }.checkAcquisition()
    }

    /** Changes many titles at once. Throws a [MonitoringPreviewException] when [UpdateMonitoringBody.expected] is outdated. */
    suspend fun updateMonitoring(body: UpdateMonitoringBody) {
        core.http.put("$WANTED/monitoring") { jsonBody(body) }.checkMonitoring()
    }

    /** What [updateMonitoring] would mean. */
    suspend fun previewMonitoring(body: UpdateMonitoringBody): MonitoringPreview =
        core.http
            .post("$WANTED/monitoring/preview") { jsonBody(body) }
            .checkAcquisition()
            .body()

    /** Returns at once, the server searches in the background and downloads what it finds. */
    suspend fun searchWanted(body: SearchWantedBody): SearchNowResponse =
        core.http
            .post("$WANTED/search") { jsonBody(body) }
            .checkAcquisition()
            .body()

    /**
     * Which of several files belongs to a version.
     *
     * @return episodes that would lose their file. Nothing was changed when there are any.
     */
    suspend fun chooseFile(
        metadataId: MetadataId,
        body: ChooseFileBody,
    ): List<AcquisitionEpisode> {
        val response = core.http.put("$WANTED/$metadataId/file") { jsonBody(body) }
        response.readConflict<ChooseFileConflict>()?.let { return it.episodes }
        response.checkAcquisition()
        return emptyList()
    }

    /** Everything about a release that is suggested, with its score. */
    suspend fun getSuggestion(id: ReleaseSearchId): FoundRelease =
        core.http
            .get("$WANTED/suggestions/$id")
            .checkAcquisition()
            .body()

    /**
     * Throws a [ReleaseFileChoiceException] when it needs a [fileId].
     *
     * @param fileId see [DownloadReleaseBody.fileId].
     */
    suspend fun downloadSuggestion(
        id: ReleaseSearchId,
        fileId: String? = null,
    ): AcquisitionInfo {
        val response = core.http.post("$WANTED/suggestions/$id") { parameter("fileId", fileId) }
        response.checkFiles()
        return response.checkAcquisition().body()
    }

    /** The release isn't suggested or downloaded for the title again. The next one can be suggested then. */
    suspend fun rejectSuggestion(id: ReleaseSearchId) {
        core.http.delete("$WANTED/suggestions/$id").checkAcquisition()
    }

    suspend fun getLibraryImports(): LibraryImportsResponse =
        core.http
            .get(IMPORTS)
            .checkAcquisition()
            .body()

    /** Null when it was saved, else why not. */
    suspend fun saveLibraryImport(
        id: LibraryId,
        settings: LibraryImportSettings,
    ): FileNamePreviewResponse? {
        val response = core.http.put("$IMPORTS/$id") { jsonBody(settings) }
        if (response.status == HttpStatusCode.BadRequest) return response.body<FileNamePreviewResponse>()
        response.checkAcquisition()
        return null
    }

    /** Nothing is imported into the library anymore. */
    suspend fun deleteLibraryImport(id: LibraryId) {
        core.http.delete("$IMPORTS/$id").checkAcquisition()
    }

    suspend fun previewNames(body: FileNamePreviewBody): FileNamePreviewResponse =
        core.http
            .post("$IMPORTS/preview") { jsonBody(body) }
            .checkAcquisition()
            .body()

    private companion object {
        const val ACQUISITIONS = "/api/acquisitions"
        const val BLOCKED = "/api/blocked-releases"
        const val RELEASES = "/api/releases"
        const val SEARCHES = "$RELEASES/searches"
        const val WANTED = "/api/wanted"
        const val IMPORTS = "/api/library-imports"
    }
}

internal inline fun <reified T : Any> HttpRequestBuilder.jsonBody(body: T) {
    contentType(ContentType.Application.Json)
    setBody(body)
}

/** Null when it's something else than a [T], like an [AcquisitionError]. */
private suspend inline fun <reified T : Any> HttpResponse.readConflict(): T? {
    if (status != HttpStatusCode.Conflict) return null
    val answer = bodyAsText()
    return if (answer.readOrNull<AcquisitionError>() == null) answer.readOrNull<T>() else null
}

internal inline fun <reified T : Any> String.readOrNull(): T? =
    try {
        json.decodeFromString<T>(this)
    } catch (_: SerializationException) {
        null
    }

private suspend fun HttpResponse.checkFiles() {
    readConflict<ReleaseFileChoice>()?.takeIf { it.files.isNotEmpty() }?.let { throw ReleaseFileChoiceException(it) }
}

private suspend fun HttpResponse.checkMonitoring(): HttpResponse {
    readConflict<MonitoringPreview>()?.let { throw MonitoringPreviewException(it) }
    return checkAcquisition()
}

/** Both kinds of answers look alike, and some problems have the same name. Those of the download come first. */
private suspend fun HttpResponse.checkRequestIds() {
    val answer = bodyAsText()
    if (answer.readOrNull<AcquisitionError>()?.problem != null) return
    answer.readOrNull<RequestError>()?.problem?.let { throw RequestsException(it) }
}

/** Throws an [AcquisitionsException] when the server knows why something isn't possible. */
internal suspend fun HttpResponse.checkAcquisition(): HttpResponse {
    if (status.isSuccess()) return this
    val answer = bodyAsText()
    val error = answer.readOrNull<AcquisitionError>()
    if (error != null) throw AcquisitionsException(error.problem, error.clientProblem, error.providerProblem, error.refusal, error.refused)
    orThrow()
    return this
}
