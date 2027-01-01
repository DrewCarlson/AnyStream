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
package anystream.service.subsonic

import anystream.db.MusicPlaylistDao
import anystream.di.ServerScope
import anystream.models.UserListId
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.PlaylistBody
import anystream.service.PlaylistNotifier
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.json.JsonObject
import kotlin.time.Instant

/** Answers with the music playlists of the user, and changes them. */
@SingleIn(ServerScope::class)
@Inject
class SubsonicPlaylists(
    private val playlistDao: MusicPlaylistDao,
    private val titles: SubsonicTitles,
    private val notifier: PlaylistNotifier,
) {
    /** Null for a [method] that isn't known here. */
    internal suspend fun answer(
        method: String,
        request: SubsonicRequest,
    ): JsonObject? =
        when (method) {
            "getPlaylists" -> getPlaylists(request)
            "getPlaylist" -> getPlaylist(request, UserListId(request.requireText("id")))
            "createPlaylist" -> createPlaylist(request)
            "updatePlaylist" -> updatePlaylist(request)
            "deletePlaylist" -> deletePlaylist(request)
            else -> null
        }

    private suspend fun getPlaylists(request: SubsonicRequest): JsonObject {
        val createdAt = playlistDao.findCreationTimes(request.userId)
        val playlists = playlistDao.findAll(request.userId, request.access).mapNotNull { playlist ->
            val found = playlistDao.findWithTracks(request.userId, playlist.id, request.access) ?: return@mapNotNull null
            describe(found, request, createdAt[playlist.id])
        }
        return subsonicObject("playlists" to subsonicObject("playlist" to playlists))
    }

    private suspend fun getPlaylist(
        request: SubsonicRequest,
        id: UserListId,
    ): JsonObject {
        val found = playlistDao.findWithTracks(request.userId, id, request.access) ?: notFound()
        val playlist = describe(found, request, playlistDao.findCreationTimes(request.userId)[id])
        val entries = subsonicObject("entry" to titles.describeTracks(found.tracks, request.access))
        return subsonicObject("playlist" to JsonObject(playlist + entries))
    }

    private fun describe(
        found: MusicPlaylistResponse,
        request: SubsonicRequest,
        createdAt: Instant?,
    ): JsonObject {
        val playlist = found.playlist
        return subsonicObject(
            "id" to playlist.id.value,
            "name" to playlist.name,
            "owner" to (playlist.ownerName ?: request.username),
            "public" to false,
            "songCount" to found.tracks.size,
            "duration" to found.tracks.totalSeconds(),
            "created" to createdAt?.toString(),
            // Later changes aren't stored.
            "changed" to createdAt?.toString(),
            "coverArt" to playlist.posterIds.firstOrNull()?.value,
        )
    }

    /** With an id, the tracks of that playlist are replaced. */
    private suspend fun createPlaylist(request: SubsonicRequest): JsonObject {
        val trackIds = request.ids("songId")
        val existing = request.text("playlistId")?.let(::UserListId)
        if (existing != null) {
            findEditable(request, existing)
            // Nothing changes when the name is refused.
            val name = request.findName()
            notifier.announce(existing) {
                if (name != null) playlistDao.rename(request.userId, existing, name)
                playlistDao.replaceTracks(request.userId, existing, trackIds, request.access)
            }
            return getPlaylist(request, existing)
        }
        request.requireText("name")
        val id = playlistDao.create(request.userId, checkNotNull(request.findName())).id
        playlistDao.addTracks(request.userId, id, trackIds, request.access)
        return getPlaylist(request, id)
    }

    /** The numbers of the tracks to remove are those from before the others are added. */
    private suspend fun updatePlaylist(request: SubsonicRequest): JsonObject {
        val id = UserListId(request.requireText("playlistId"))
        val tracks = findEditable(request, id).tracks
        notifier.announce(id) {
            request.findName()?.let { playlistDao.rename(request.userId, id, it) }
            request
                .texts("songIndexToRemove")
                .mapNotNull { it.toIntOrNull()?.let(tracks::getOrNull) }
                .forEach { playlistDao.remove(request.userId, id, it.id) }
            val added = request.ids("songIdToAdd")
            if (added.isNotEmpty()) playlistDao.addTracks(request.userId, id, added, request.access)
        }
        return subsonicObject()
    }

    private suspend fun findEditable(
        request: SubsonicRequest,
        id: UserListId,
    ): MusicPlaylistResponse {
        val found = playlistDao.findWithTracks(request.userId, id, request.access) ?: notFound()
        if (!found.playlist.canEdit) throw SubsonicException(SubsonicError.NOT_ALLOWED, "Only the owner can change this playlist")
        return found
    }

    private suspend fun deletePlaylist(request: SubsonicRequest): JsonObject {
        val id = UserListId(request.requireText("id"))
        if (!notifier.announce(id) { playlistDao.delete(request.userId, id) }) notFound()
        return subsonicObject()
    }

    private fun SubsonicRequest.findName(): String? =
        text("name")?.also {
            if (it.length > PlaylistBody.MAX_NAME_LENGTH) throw SubsonicException(SubsonicError.GENERIC, "The name is too long")
        }
}
