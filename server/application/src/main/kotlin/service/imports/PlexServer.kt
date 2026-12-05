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
package anystream.service.imports

import anystream.models.api.ImportServer
import anystream.models.api.ImportServerLibrary
import anystream.models.api.ImportServerUser
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private const val PAGE_SIZE = 500

/** The owner always has this id on their own server. */
private const val OWNER_ID = "1"

private const val MOVIE_TYPE = 1
private const val SHOW_TYPE = 2
private const val EPISODE_TYPE = 4

private val NO_ACCESS = setOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden, HttpStatusCode.NotFound).map { it.value }

/** Like "com.plexapp.agents.imdb://tt0209144?lang=en", from before Plex had several ids for a title. */
private val LEGACY_ID = Regex("""com\.plexapp\.agents\.(imdb|themoviedb)://([^/?]+).*""")

/**
 * Uses the API described at https://developer.plex.tv/pms/. A server tells the state of titles and the playlists only for
 * the user of the token, and what all others have watched only with the token of its owner. The watchlist isn't on
 * the server, but at plex.tv.
 */
internal class PlexServer(
    private val connection: MediaServerConnection,
) : MediaServer {
    private class Entry(
        val title: RemoteTitle,
        /** Of the user of the token, null when they never played it. */
        val state: RemoteState?,
    )

    /** Movies and episodes by their id, read once for all users. */
    private var catalog: Map<String, Entry>? = null

    override suspend fun connect(): ConnectedServer {
        val info = get("/")
        val id = info.machineIdentifier ?: throw ImportException("There is no Plex server at this address.")
        // Only the owner can see the others.
        val accounts = try {
            get("/accounts").accounts.filter { !it.name.isNullOrBlank() && it.id != null && it.id != "0" }
        } catch (e: ImportException) {
            if (e.status !in NO_ACCESS) throw e
            emptyList()
        }
        val users = accounts.map { ImportServerUser(it.id!!, it.name!!, hasEverything = it.id == OWNER_ID) }
        return ConnectedServer(
            id = id,
            view = ImportServer(
                name = info.friendlyName ?: "Plex",
                version = info.version,
                users = users.ifEmpty { listOf(ImportServerUser(OWNER_ID, "The user of the token")) },
                libraries = findSections().map { ImportServerLibrary(it.title.orEmpty(), it.isSupported) },
            ),
        )
    }

    override suspend fun findStates(
        userId: String,
        onProgress: OnProgress,
    ): List<RemoteState> {
        val catalog = loadCatalog(onProgress)
        return if (userId == OWNER_ID) catalog.values.mapNotNull(Entry::state) else findHistory(userId, catalog, onProgress)
    }

    private suspend fun findHistory(
        userId: String,
        catalog: Map<String, Entry>,
        onProgress: OnProgress,
    ): List<RemoteState> {
        val states = LinkedHashMap<String, RemoteState>()
        val parameters = mapOf("accountID" to userId, "sort" to "viewedAt:desc")
        readAll("/status/sessions/history/all", parameters, onProgress) { play ->
            // The first one is the latest.
            val title = play.ratingKey?.let { catalog[it]?.title } ?: play.toTitle(emptyMap()) ?: return@readAll
            states.getOrPut(title.id) { RemoteState(title, isWatched = true, changedAt = play.viewedAt.toInstant()) }
        }
        return states.values.toList()
    }

    override suspend fun findFavorites(userId: String): List<RemoteTitle> = emptyList()

    override suspend fun findPlaylists(userId: String): List<RemotePlaylist> {
        if (userId != OWNER_ID) return emptyList()
        val catalog = loadCatalog { _, _ -> }
        val playlists = mutableListOf<PlexItem>()
        // The content of smart playlists is the result of a search.
        readAll("/playlists", mapOf("playlistType" to "video", "smart" to 0)) { playlists += it }
        return playlists.mapNotNull { playlist ->
            val id = playlist.ratingKey ?: return@mapNotNull null
            val titles = mutableListOf<RemoteTitle>()
            readAll("/playlists/$id/items") { item ->
                (item.ratingKey?.let { catalog[it]?.title } ?: item.toTitle(emptyMap()))?.let(titles::add)
            }
            RemotePlaylist(id, playlist.title.orEmpty(), titles)
        }
    }

    private suspend fun findSections(): List<PlexDirectory> = get("/library/sections/all").directories

    private suspend fun loadCatalog(onProgress: OnProgress): Map<String, Entry> {
        catalog?.let { return it }
        val entries = HashMap<String, Entry>()
        val shows = HashMap<String, RemoteShow>()

        suspend fun read(
            section: PlexDirectory,
            type: Int,
            onItem: (PlexItem) -> Unit,
        ) = readAll(
            path = "/library/sections/${section.key}/all",
            parameters = mapOf("type" to type, "includeGuids" to 1, "excludeFields" to "summary,tagline"),
            onProgress = onProgress,
            onItem = onItem,
        )

        fun add(item: PlexItem) {
            val title = item.toTitle(shows) ?: return
            entries[title.id] = Entry(title, item.toState(title))
        }
        for (section in findSections().filter { it.isSupported }) {
            if (section.type == "movie") {
                read(section, MOVIE_TYPE, ::add)
            } else {
                read(section, SHOW_TYPE) { show ->
                    val id = show.ratingKey ?: return@read
                    shows[id] = RemoteShow(id, show.title.orEmpty(), show.findIds())
                }
                read(section, EPISODE_TYPE, ::add)
            }
        }
        return entries.also { catalog = it }
    }

    private suspend fun get(
        path: String,
        parameters: Map<String, Any> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): PlexContainer = connection.get(path, PlexAnswer.serializer(), parameters, headers).container

    private suspend fun readAll(
        path: String,
        parameters: Map<String, Any> = emptyMap(),
        onProgress: OnProgress = { _, _ -> },
        onItem: (PlexItem) -> Unit,
    ) {
        var done = 0
        while (true) {
            val headers = mapOf("X-Plex-Container-Start" to "$done", "X-Plex-Container-Size" to "$PAGE_SIZE")
            val page = get(path, parameters, headers)
            page.items.forEach(onItem)
            done += page.items.size
            // Without a total, the answer has no pages.
            val total = page.totalSize ?: done
            onProgress(done, total)
            if (page.items.isEmpty() || done >= total) return
        }
    }
}

/** @param shows by their id, of an unknown one only the name is used. */
private fun PlexItem.toTitle(shows: Map<String, RemoteShow>): RemoteTitle? {
    val name = title.orEmpty()
    val path = media.firstNotNullOfOrNull { version -> version.parts.firstNotNullOfOrNull(PlexPart::file) }
    return when (type) {
        // The history also has titles that are no longer on the server.
        "movie" -> {
            RemoteMovie(ratingKey ?: "movie $name", name, findIds(), path)
        }

        "episode" -> {
            val showName = grandparentTitle.orEmpty()
            val showId = grandparentRatingKey ?: "show $showName"
            RemoteEpisode(
                id = ratingKey ?: "$showId $parentIndex $index",
                name = name,
                show = shows[showId] ?: RemoteShow(showId, showName, RemoteIds()),
                season = parentIndex,
                numbers = index?.let { it..it },
                path = path,
            )
        }

        else -> {
            null
        }
    }
}

private fun PlexItem.toState(title: RemoteTitle): RemoteState? {
    val isWatched = (viewCount ?: 0) > 0
    val position = (viewOffset ?: 0L).milliseconds.takeIf(Duration::isPositive)
    if (!isWatched && position == null && userRating == null) return null
    val runtime = duration?.milliseconds?.takeIf(Duration::isPositive)
    return RemoteState(title, isWatched, lastViewedAt.toInstant(), position, runtime, userRating)
}

private fun PlexItem.findIds(): RemoteIds {
    val ids = guids
        .mapNotNull { it.id }
        .associate { it.substringBefore("://") to it.substringAfter("://") }
    val (legacyKind, legacyId) = guid?.let { LEGACY_ID.matchEntire(it) }?.groupValues?.drop(1) ?: listOf(null, null)
    return RemoteIds(
        tmdb = (ids["tmdb"] ?: legacyId.takeIf { legacyKind == "themoviedb" })?.toIntOrNull(),
        imdb = ids["imdb"] ?: legacyId.takeIf { legacyKind == "imdb" },
    )
}

private fun Long?.toInstant(): Instant? = this?.takeIf { it > 0 }?.let { Instant.fromEpochSeconds(it) }

@Serializable
private class PlexAnswer(
    @SerialName("MediaContainer")
    val container: PlexContainer = PlexContainer(),
)

/** What all answers consist of, each has only some of it. */
@Serializable
private class PlexContainer(
    val machineIdentifier: String? = null,
    val friendlyName: String? = null,
    val version: String? = null,
    val totalSize: Int? = null,
    @SerialName("Directory")
    val directories: List<PlexDirectory> = emptyList(),
    @SerialName("Account")
    val accounts: List<PlexAccount> = emptyList(),
    @SerialName("Metadata")
    val items: List<PlexItem> = emptyList(),
)

@Serializable
private class PlexDirectory(
    val key: String? = null,
    val type: String? = null,
    val title: String? = null,
) {
    val isSupported: Boolean get() = type == "movie" || type == "show"
}

@Serializable
private class PlexAccount(
    val id: String? = null,
    val name: String? = null,
)

@Serializable
private class PlexItem(
    val ratingKey: String? = null,
    val grandparentRatingKey: String? = null,
    val type: String? = null,
    val title: String? = null,
    val grandparentTitle: String? = null,
    val index: Int? = null,
    val parentIndex: Int? = null,
    val guid: String? = null,
    @SerialName("Guid")
    val guids: List<PlexGuid> = emptyList(),
    /** In milliseconds, like [viewOffset]. */
    val duration: Long? = null,
    val viewOffset: Long? = null,
    val viewCount: Int? = null,
    /** In seconds, like [viewedAt]. */
    val lastViewedAt: Long? = null,
    val viewedAt: Long? = null,
    val userRating: Double? = null,
    @SerialName("Media")
    val media: List<PlexMedia> = emptyList(),
)

@Serializable
private class PlexGuid(
    val id: String? = null,
)

@Serializable
private class PlexMedia(
    @SerialName("Part")
    val parts: List<PlexPart> = emptyList(),
)

@Serializable
private class PlexPart(
    val file: String? = null,
)
