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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Instant

private const val PAGE_SIZE = 500

/** As many ids as fit into an address. */
private const val IDS_SIZE = 50

private const val ITEM_FIELDS = "ProviderIds,Path"

/** Null and unknown libraries can contain movies and shows, too. */
private val OTHER_LIBRARIES = setOf("music", "musicvideos", "homevideos", "boxsets", "books", "photos", "playlists", "livetv")

/** Uses the API described at https://api.jellyfin.org/. With an API key, it tells everything about all users. */
internal class JellyfinServer(
    private val connection: MediaServerConnection,
) : MediaServer {
    /** Of all episodes until now by their id. */
    private val shows = HashMap<String, RemoteShow>()

    override suspend fun connect(): ConnectedServer {
        val info = connection.get("/System/Info", JellyfinInfo.serializer())
        val id = info.id ?: throw ImportException("Couldn't find a Jellyfin server at this address.")
        val users = connection.get("/Users", ListSerializer(JellyfinUser.serializer()))
        val libraries = connection.get("/Library/VirtualFolders", ListSerializer(JellyfinLibrary.serializer()))
        return ConnectedServer(
            id = id,
            view = ImportServer(
                name = info.name ?: "Jellyfin",
                version = info.version,
                users = users.map { ImportServerUser(it.id, it.name.orEmpty()) },
                libraries = libraries.map { ImportServerLibrary(it.name.orEmpty(), it.type?.lowercase() !in OTHER_LIBRARIES) },
            ),
        )
    }

    override suspend fun findStates(
        userId: String,
        onProgress: OnProgress,
    ): List<RemoteState> {
        val videos = mapOf("includeItemTypes" to "Movie,Episode")
        val watched = findItems(userId, videos + ("filters" to "IsPlayed"), onProgress)
        val started = findItems(userId, videos + ("filters" to "IsResumable"), onProgress)
        val items = (watched + started).distinctBy { it.id }
        val titles = toTitles(userId, items)
        return items.mapNotNull { item ->
            val state = item.userData ?: return@mapNotNull null
            RemoteState(
                title = titles[item.id] ?: return@mapNotNull null,
                isWatched = state.isPlayed,
                changedAt = state.lastPlayedAt?.let(::parseTime),
                position = state.position.toDuration(),
                runtime = item.runtime.toDuration(),
                rating = state.rating,
            )
        }
    }

    override suspend fun findFavorites(userId: String): List<RemoteTitle> {
        val items = findItems(userId, mapOf("includeItemTypes" to "Movie,Series", "isFavorite" to true))
        val titles = toTitles(userId, items)
        return items.mapNotNull { titles[it.id] }
    }

    override suspend fun findPlaylists(userId: String): List<RemotePlaylist> =
        findItems(userId, mapOf("includeItemTypes" to "Playlist"), fields = "CanDelete")
            // Those of others that they can only see.
            .filter { it.canDelete != false }
            .map { playlist ->
                val items = readAll("/Playlists/${playlist.id}/Items", mapOf("userId" to userId, "fields" to ITEM_FIELDS))
                val titles = toTitles(userId, items)
                RemotePlaylist(playlist.id, playlist.name.orEmpty(), items.mapNotNull { titles[it.id] })
            }

    private suspend fun findItems(
        userId: String,
        parameters: Map<String, Any>,
        onProgress: OnProgress = { _, _ -> },
        fields: String = ITEM_FIELDS,
    ): List<JellyfinItem> {
        val query = mapOf(
            "userId" to userId,
            "recursive" to true,
            "fields" to fields,
            // Episodes that are only known to exist.
            "excludeLocationTypes" to "Virtual",
            "collapseBoxSetItems" to false,
            "sortBy" to "DateCreated,SortName",
            "enableImages" to false,
        )
        return readAll("/Items", query + parameters, onProgress)
    }

    private suspend fun readAll(
        path: String,
        parameters: Map<String, Any>,
        onProgress: OnProgress = { _, _ -> },
    ): List<JellyfinItem> {
        val items = mutableListOf<JellyfinItem>()
        val ids = mutableSetOf<String>()
        while (true) {
            val pageParameters = parameters + mapOf("startIndex" to items.size, "limit" to PAGE_SIZE)
            val page = connection.get(path, JellyfinItems.serializer(), pageParameters)
            val total = page.total
            val hasNew = page.items.count { ids.add(it.id) } > 0
            // Without a total, a server that always sends the first page would never end.
            if (total == null && !hasNew && items.isNotEmpty()) return items
            items += page.items
            onProgress(items.size, total ?: items.size)
            val isLast = if (total == null) page.items.size < PAGE_SIZE else items.size >= total
            if (page.items.isEmpty() || isLast) return items
        }
    }

    /** Movies, shows and episodes by their id. */
    private suspend fun toTitles(
        userId: String,
        items: List<JellyfinItem>,
    ): Map<String, RemoteTitle> {
        val unknown = items.mapNotNull { it.seriesId }.distinct() - shows.keys
        for (ids in unknown.chunked(IDS_SIZE)) {
            val query = mapOf("userId" to userId, "ids" to ids.joinToString(","), "fields" to "ProviderIds", "enableImages" to false)
            readAll("/Items", query).forEach { shows[it.id] = RemoteShow(it.id, it.name.orEmpty(), it.findIds()) }
        }
        return items.mapNotNull { item -> item.toTitle(shows)?.let { item.id to it } }.toMap()
    }
}

private fun JellyfinItem.toTitle(shows: Map<String, RemoteShow>): RemoteTitle? {
    val name = name.orEmpty()
    return when (type) {
        "Movie" -> {
            RemoteMovie(id, name, findIds(), path)
        }

        "Series" -> {
            RemoteShow(id, name, findIds())
        }

        "Episode" -> {
            val showName = seriesName.orEmpty()
            RemoteEpisode(
                id = id,
                name = name,
                show = shows[seriesId] ?: RemoteShow(seriesId ?: "show $showName", showName, RemoteIds()),
                season = season,
                numbers = number?.let { it..maxOf(it, lastNumber ?: it) },
                path = path,
            )
        }

        else -> {
            null
        }
    }
}

private fun JellyfinItem.findIds(): RemoteIds {
    val ids = providerIds.mapKeys { (provider) -> provider.lowercase() }
    return RemoteIds(ids["tmdb"]?.toIntOrNull(), ids["imdb"])
}

/** Jellyfin uses the first year for "never", and old versions leave out the time zone. */
private fun parseTime(text: String): Instant? =
    (Instant.parseOrNull(text) ?: Instant.parseOrNull("${text}Z"))?.takeIf { it > Instant.fromEpochMilliseconds(0) }

/** From units of 100 nanoseconds. */
private fun Long?.toDuration(): Duration? = this?.takeIf { it > 0 }?.let { (it / 10).microseconds }

@Serializable
private class JellyfinInfo(
    @SerialName("Id")
    val id: String? = null,
    @SerialName("ServerName")
    val name: String? = null,
    @SerialName("Version")
    val version: String? = null,
)

@Serializable
private class JellyfinUser(
    @SerialName("Id")
    val id: String,
    @SerialName("Name")
    val name: String? = null,
)

@Serializable
private class JellyfinLibrary(
    @SerialName("Name")
    val name: String? = null,
    @SerialName("CollectionType")
    val type: String? = null,
)

@Serializable
private class JellyfinItems(
    @SerialName("Items")
    val items: List<JellyfinItem> = emptyList(),
    @SerialName("TotalRecordCount")
    val total: Int? = null,
)

@Serializable
private class JellyfinItem(
    @SerialName("Id")
    val id: String,
    @SerialName("Name")
    val name: String? = null,
    @SerialName("Type")
    val type: String? = null,
    @SerialName("SeriesId")
    val seriesId: String? = null,
    @SerialName("SeriesName")
    val seriesName: String? = null,
    @SerialName("ParentIndexNumber")
    val season: Int? = null,
    @SerialName("IndexNumber")
    val number: Int? = null,
    @SerialName("IndexNumberEnd")
    val lastNumber: Int? = null,
    @SerialName("RunTimeTicks")
    val runtime: Long? = null,
    @SerialName("Path")
    val path: String? = null,
    @SerialName("ProviderIds")
    val providerIds: Map<String, String?> = emptyMap(),
    @SerialName("CanDelete")
    val canDelete: Boolean? = null,
    @SerialName("UserData")
    val userData: JellyfinUserData? = null,
)

@Serializable
private class JellyfinUserData(
    @SerialName("Played")
    val isPlayed: Boolean = false,
    @SerialName("PlaybackPositionTicks")
    val position: Long? = null,
    @SerialName("LastPlayedDate")
    val lastPlayedAt: String? = null,
    @SerialName("Rating")
    val rating: Double? = null,
)
