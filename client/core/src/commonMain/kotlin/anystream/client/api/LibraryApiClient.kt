/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import anystream.client.SessionDataStore
import anystream.client.json
import anystream.commands.CommandAcceptance
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.RefreshDepth
import anystream.models.TagId
import anystream.models.api.AddLibraryFolderRequest
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeLayout
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.LibraryFolderList
import anystream.models.api.LibraryNfoOptions
import anystream.models.api.ListFilesResponse
import anystream.models.api.MediaLinkMatchResult
import anystream.models.api.MediaLinkResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaScanRequest
import anystream.models.api.MissingFilesResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.PersonResponse
import anystream.models.api.PinnedRowId
import anystream.models.api.Popular
import anystream.models.api.RandomTitle
import anystream.models.api.RefreshMetadataRequest
import anystream.models.api.RemoveMissingFilesResponse
import anystream.models.api.SearchResponse
import anystream.models.api.TvShowsResponse
import anystream.models.api.WatchlistResponse
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode.Companion.MethodNotAllowed
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

private const val LIBRARIES_KEY = "libraries"

/** The id of the user who can see the stored libraries. */
private const val LIBRARIES_USER_KEY = "libraries_user"

class LibraryApiClient(
    private val core: AnyStreamApiCore,
    private val dataStore: SessionDataStore,
) {
    private val librariesState = MutableStateFlow<List<Library>>(emptyList())

    /** Starts from the stored list and is replaced by every successful [getLibraries]. */
    val libraries: StateFlow<List<Library>> = librariesState.asStateFlow()

    init {
        core.scope.launch {
            core.sessionManager.userFlow.map { it?.id }.distinctUntilChanged().collectLatest { userId ->
                val storedUserId = dataStore.read(LIBRARIES_USER_KEY)
                // Older versions didn't store the user, who is still the same then.
                if (userId == null || (storedUserId != null && storedUserId != userId.value)) {
                    dataStore.remove(LIBRARIES_KEY)
                    librariesState.value = emptyList()
                }
                if (userId == null) {
                    dataStore.remove(LIBRARIES_USER_KEY)
                } else {
                    dataStore.write(LIBRARIES_USER_KEY, userId.value)
                    loadLibraries()
                }
            }
        }
    }

    private suspend fun loadLibraries() {
        val cached = readCachedLibraries()
        if (cached != null) librariesState.value = cached
        var attempt = 0
        while (true) {
            try {
                getLibraries()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (cached != null) return
                delay((2.seconds * attempt++).coerceAtMost(15.seconds))
            }
        }
    }

    private fun readCachedLibraries(): List<Library>? =
        try {
            dataStore.read(LIBRARIES_KEY)?.run(json::decodeFromString)
        } catch (_: Throwable) {
            dataStore.remove(LIBRARIES_KEY)
            null
        }

    suspend fun getHomeData(): HomeResponse = core.http.get("/api/home").bodyOrThrow()

    /** All rows of the home screen in the order of the user, also hidden ones. */
    suspend fun getHomeLayout(): List<HomeRow> =
        core.http
            .get("/api/home/layout")
            .bodyOrThrow<HomeLayout>()
            .rows

    /** Orders and hides rows, see [setPinned] to add or remove them. */
    suspend fun saveHomeLayout(rows: List<HomeRow>) {
        core.http
            .put("/api/home/layout") {
                contentType(ContentType.Application.Json)
                setBody(HomeLayout(rows))
            }.orThrow()
    }

    /** Adds a collection, playlist or library to the home screen or removes it. The server refuses more than [PinnedRowId.MAX_COUNT]. */
    suspend fun setPinned(
        id: PinnedRowId,
        isPinned: Boolean,
    ) {
        val path = "/api/home/rows/$id"
        (if (isPinned) core.http.put(path) else core.http.delete(path)).orThrow()
    }

    /** An unwatched title that matches the filters of [query], in one library or in all of them. */
    suspend fun findRandomTitle(
        libraryId: LibraryId? = null,
        query: LibraryQuery = LibraryQuery(),
    ): RandomTitle =
        core.http
            .get("/api/home/random") {
                parameter("libraryId", libraryId?.value)
                query(query)
            }.bodyOrThrow()

    suspend fun getHomeWatching(): CurrentlyWatching = core.http.get("/api/home/watching").bodyOrThrow()

    suspend fun getHomePopular(): Popular = core.http.get("/api/home/popular").bodyOrThrow()

    suspend fun getMovies(
        libraryId: LibraryId,
        offset: Int = -1,
        limit: Int = -1,
        query: LibraryQuery = LibraryQuery(),
    ): MoviesResponse =
        core.http
            .get("/api/library/${libraryId.value}") {
                if (offset != -1) {
                    parameter("offset", offset)
                }
                if (limit != -1) {
                    parameter("limit", limit)
                }
                parameter("includeLinks", true)
                query(query)
            }.bodyOrThrow()

    suspend fun getTvShows(
        libraryId: LibraryId,
        offset: Int = -1,
        limit: Int = -1,
        query: LibraryQuery = LibraryQuery(),
    ): TvShowsResponse =
        core.http
            .get("/api/library/${libraryId.value}") {
                if (offset != -1) {
                    parameter("offset", offset)
                }
                if (limit != -1) {
                    parameter("limit", limit)
                }
                parameter("includeLinks", false)
                query(query)
            }.bodyOrThrow()

    private fun HttpRequestBuilder.query(query: LibraryQuery) {
        parameter("sort", query.sort.name)
        parameter("descending", query.descending)
        parameter("genre", query.genre?.value)
        parameter("decade", query.decade)
        parameter("contentRating", query.contentRating)
        parameter("watched", query.watched)
        parameter("minRating", query.minRating)
        parameter("resolution", query.resolution?.name)
        parameter("addedWithin", query.addedWithin)
        parameter("isStarted", query.isStarted)
        parameter("isHdr", query.isHdr)
        parameter("audioLanguage", query.audioLanguage)
    }

    suspend fun getLibraryFilters(libraryId: LibraryId): LibraryFilters =
        core.http.get("/api/library/${libraryId.value}/filters").bodyOrThrow()

    /** Where each letter starts among the titles that [query] lists, empty when they aren't sorted by title. */
    suspend fun getLetters(
        libraryId: LibraryId,
        query: LibraryQuery,
    ): Map<String, Int> = core.http.get("/api/library/${libraryId.value}/letters") { query(query) }.bodyOrThrow()

    suspend fun getPerson(personId: TagId): PersonResponse = core.http.get("/api/people/${personId.value}").bodyOrThrow()

    /** Mark a movie or episode, or all episodes of a season or show. */
    suspend fun setWatched(
        mediaId: MetadataId,
        isWatched: Boolean,
    ) {
        val path = "/api/media/${mediaId.value}/watched"
        (if (isWatched) core.http.put(path) else core.http.delete(path)).orThrow()
    }

    /** Forget the position of a movie, or of all episodes of the show, so it isn't continued on the home screen. */
    suspend fun removeFromWatching(mediaId: MetadataId) {
        core.http.delete("/api/media/${mediaId.value}/progress").orThrow()
    }

    /** Undo [removeFromWatching], which the server can do for some minutes. */
    suspend fun restoreToWatching(mediaId: MetadataId) {
        core.http.put("/api/media/${mediaId.value}/progress").orThrow()
    }

    /** Mark all episodes of the show before [episodeId]. */
    suspend fun setPreviousWatched(episodeId: MetadataId) {
        core.http.put("/api/media/${episodeId.value}/previous/watched").orThrow()
    }

    /** Rate a movie or show, null forgets it. */
    suspend fun setRating(
        mediaId: MetadataId,
        rating: Int?,
    ) {
        core.http
            .put("/api/media/${mediaId.value}/rating") {
                contentType(ContentType.Application.Json)
                setBody(PersonalRating(rating))
            }.orThrow()
    }

    /** Null for older servers, where it is only a part of [getHomeData]. */
    suspend fun getWatchlist(): WatchlistResponse? {
        val response = core.http.get("/api/watchlist")
        // They can also answer unknown paths with the web client.
        val isUnknown = response.status == NotFound || response.status == MethodNotAllowed ||
            response.contentType()?.match(ContentType.Text.Html) == true
        return if (isUnknown) null else response.bodyOrThrow<WatchlistResponse>()
    }

    /** Add a movie or show to what the user wants to watch, or remove it. */
    suspend fun setInWatchlist(
        mediaId: MetadataId,
        isInWatchlist: Boolean,
    ) {
        val path = "/api/watchlist/${mediaId.value}"
        (if (isInWatchlist) core.http.put(path) else core.http.delete(path)).orThrow()
    }

    suspend fun getLibraries(): List<Library> {
        val userId = core.sessionManager.fetchUser()?.id
        val newList: List<Library> = core.http.get("/api/library").bodyOrThrow()
        // The user may have logged out or switched to another one while the request was running.
        if (userId != null && core.sessionManager.fetchUser()?.id == userId) {
            dataStore.write(LIBRARIES_KEY, json.encodeToString(newList))
            librariesState.value = newList
        }
        return newList
    }

    suspend fun addLibraryFolder(
        libraryId: LibraryId,
        path: String,
    ): CommandAcceptance {
        return core.http
            .put("/api/library/${libraryId.value}") {
                contentType(ContentType.Application.Json)
                setBody(AddLibraryFolderRequest(path))
            }.bodyOrThrow()
    }

    suspend fun removeMediaLink(mediaLinkId: MediaLinkId) {
        core.http.delete("/api/medialink/${mediaLinkId.value}").orThrow()
    }

    suspend fun getDirectories(libraryId: LibraryId): List<Directory> =
        core.http.get("/api/library/${libraryId.value}/directories").bodyOrThrow()

    suspend fun removeDirectory(directoryId: DirectoryId): CommandAcceptance {
        return core.http.delete("/api/library/directory/${directoryId.value}").bodyOrThrow()
    }

    suspend fun scanDirectory(directoryId: DirectoryId): CommandAcceptance {
        return core.http
            .get("/api/library/directory/${directoryId.value}/scan")
            .bodyOrThrow()
    }

    suspend fun scanLibrary(libraryId: LibraryId): List<CommandAcceptance> {
        return core.http.get("/api/library/${libraryId.value}/scan").bodyOrThrow()
    }

    suspend fun getNfoOptions(libraryId: LibraryId): LibraryNfoOptions = core.http.get("/api/library/${libraryId.value}/nfo").bodyOrThrow()

    suspend fun setNfoOptions(
        libraryId: LibraryId,
        options: LibraryNfoOptions,
    ) {
        core.http
            .put("/api/library/${libraryId.value}/nfo") {
                contentType(ContentType.Application.Json)
                setBody(options)
            }.orThrow()
    }

    suspend fun getMissingFiles(libraryId: LibraryId): MissingFilesResponse =
        core.http.get("/api/library/${libraryId.value}/missing").bodyOrThrow()

    /** Remove the entries and playback positions of all missing files. */
    suspend fun removeMissingFiles(libraryId: LibraryId): RemoveMissingFilesResponse =
        core.http.delete("/api/library/${libraryId.value}/missing").bodyOrThrow()

    suspend fun getLibraryFolderList(): LibraryFolderList {
        return try {
            core.http.get("/api/medialink/libraries").bodyOrThrow()
        } catch (e: Exception) {
            e.printStackTrace()
            LibraryFolderList(emptyList())
        }
    }

    suspend fun unmappedMedia(mediaScanRequest: MediaScanRequest): List<String> {
        return core.http
            .post("/api/metadata/libraries/unmapped") {
                contentType(ContentType.Application.Json)
                setBody(mediaScanRequest)
            }.bodyOrThrow()
    }

    suspend fun lookupMedia(mediaId: MetadataId): MediaLookupResponse {
        return core.http.get("/api/media/${mediaId.value}").bodyOrThrow()
    }

    /**
     * Submit a metadata refresh for [mediaId]. The server resolves the
     * record's media type from the row itself, so callers only need the
     * id (opaque ObjectId or RemoteId form). The server queues a
     * `REFRESH_METADATA` job under [depth]; concurrent refreshes for the
     * same target are coalesced by the policy resolver.
     */
    suspend fun refreshMetadata(
        mediaId: MetadataId,
        depth: RefreshDepth,
    ): CommandAcceptance {
        return core.http
            .post("/api/metadata/${mediaId.value}/refresh") {
                contentType(ContentType.Application.Json)
                setBody(RefreshMetadataRequest(depth))
            }.bodyOrThrow()
    }

    suspend fun search(
        query: String,
        limit: Int? = null,
    ): SearchResponse {
        return core.http
            .get("/api/search") {
                parameter("query", query)
                parameter("limit", limit)
            }.bodyOrThrow()
    }

    suspend fun listFiles(
        path: String? = null,
        showFiles: Boolean = false,
    ): ListFilesResponse? {
        val response = core.http.get("/api/medialink/libraries/list-files") {
            parameter("showFiles", showFiles)
            if (!path.isNullOrBlank()) {
                parameter("root", path)
            }
        }

        if (response.status == NotFound) return null

        return response.bodyOrThrow()
    }

    suspend fun matchesFor(mediaLinkId: MediaLinkId): List<MediaLinkMatchResult> {
        return core.http.get("/api/medialink/${mediaLinkId.value}/matches").bodyOrThrow()
    }

    suspend fun matchFor(
        mediaLinkId: MediaLinkId,
        remoteId: String,
    ): CommandAcceptance {
        val body = buildJsonObject {
            put("remoteId", remoteId)
        }
        return core.http
            .put("/api/medialink/${mediaLinkId.value}/matches") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.bodyOrThrow()
    }

    suspend fun getMediaLinks(parentId: LibraryId? = null): List<MediaLink> {
        return core.http
            .get("/api/medialink") {
                parameter("parent", parentId?.value)
            }.bodyOrThrow()
    }

    suspend fun findMediaLink(
        mediaLinkId: MediaLinkId,
        includeMetadata: Boolean = true,
    ): MediaLinkResponse {
        val response = core.http.get("/api/medialink/${mediaLinkId.value}") {
            parameter("includeMetadata", includeMetadata)
        }
        return response.bodyOrThrow()
    }

    suspend fun generatePreview(mediaLinkId: MediaLinkId): Boolean {
        return core.http.post("/api/medialink/${mediaLinkId.value}/generate-preview").status == OK
    }
}
