/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.music

import anystream.client.AnyStreamClient
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.MusicTrack
import anystream.models.api.Playlist
import anystream.presentation.audiobook.authorNames
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Instant

/** Cars show few titles at a time, and all of a list has to fit into one message. */
private const val PAGE_SIZE = 100
private const val SEARCH_LIMIT = 20
private const val MAX_ARTIST_ALBUMS = 10

private val PART = Regex("[A-Za-z0-9_-]{1,64}")

/** Something to open or play in a car or another app that only knows lists. */
data class AudioCatalogItem(
    /** For [AudioCatalog], it means nothing to others. */
    val id: String,
    val title: String,
    val kind: Kind,
    val subtitle: String? = null,
    val coverId: MetadataId? = null,
    /** How much of a book was heard, from 0 to 1. Null for everything else. */
    val completion: Double? = null,
) {
    enum class Kind {
        FOLDER,
        ALBUM_FOLDER,
        ARTIST_FOLDER,
        PLAYLIST_FOLDER,
        BOOK_FOLDER,
        ALBUM,
        ARTIST,
        PLAYLIST,
        TRACK,
        BOOK,
        ;

        /** Everything else is opened. */
        val isPlayable: Boolean get() = this == TRACK || this == BOOK
    }
}

/** What to play for an item of the [AudioCatalog]. */
sealed interface AudioSelection {
    /** Never empty. */
    data class Tracks(
        val tracks: List<MusicTrack>,
        val startIndex: Int = 0,
        val isShuffled: Boolean = false,
    ) : AudioSelection

    data class Book(
        val book: AudiobookResponse,
    ) : AudioSelection
}

/**
 * The music, playlists and audiobooks of the current user as lists. The server only sends what the user may see, so
 * nothing is kept here.
 */
class AudioCatalog(
    private val client: AnyStreamClient,
) {
    /** Only has what there are libraries for. */
    private suspend fun getRoot(): List<AudioCatalogItem> {
        val kinds = client.library
            .getLibraries()
            .map { it.mediaKind }
            .toSet()
        return listOfNotNull(
            PLAYLISTS.takeIf { MediaKind.MUSIC in kinds },
            ALBUMS.takeIf { MediaKind.MUSIC in kinds },
            ARTISTS.takeIf { MediaKind.MUSIC in kinds },
            BOOKS.takeIf { MediaKind.AUDIOBOOK in kinds },
        )
    }

    /** What is in the folder, album, artist or playlist with an [id]. Empty when there is no such place. */
    suspend fun getChildren(id: String): List<AudioCatalogItem> {
        val parts = split(id) ?: return emptyList()
        val target = parts.getOrNull(1)
        return when (parts[0]) {
            ROOT_ID -> {
                getRoot()
            }

            PLAYLISTS.id -> {
                client.musicPlaylists
                    .all
                    .get()
                    .filter { it.size > 0 }
                    .map { it.toItem() }
            }

            ALBUMS.id -> {
                getOfLibraries(ALBUMS, target) { getAlbums(it, offset = parts.offset) }
            }

            ARTISTS.id -> {
                getOfLibraries(ARTISTS, target) { getArtists(it, offset = parts.offset) }
            }

            BOOKS.id -> {
                getBooks().map { it.toItem() }
            }

            "artist" -> {
                client.music
                    .getArtist(MetadataId(target ?: return emptyList()))
                    .albums
                    .map { it.toItem() }
            }

            "album", "playlist" -> {
                val tracks = getTracks(parts).map { it.toItem(id) }
                if (tracks.size > 1) listOf(shuffleItem(id)) + tracks else tracks
            }

            else -> {
                emptyList()
            }
        }
    }

    /** Null when there is no such item. */
    suspend fun getItem(id: String): AudioCatalogItem? {
        if (id == ROOT_ID) return ROOT
        val parts = split(id) ?: return null
        val target = parts.getOrNull(1)
        // Pages and tracks are only found in their list.
        if (target == null || parts.size > 2) return listOf(PLAYLISTS, ALBUMS, ARTISTS, BOOKS).find { it.id == parts[0] }
        return when (parts[0]) {
            "album" -> {
                client.music
                    .getAlbum(MetadataId(target))
                    .album
                    .toItem()
            }

            "artist" -> {
                client.music
                    .getArtist(MetadataId(target))
                    .artist
                    .toItem()
            }

            "playlist" -> {
                client.musicPlaylists
                    .get(UserListId(target))
                    .playlist
                    .toItem()
            }

            "book" -> {
                client.audiobooks
                    .getBook(MetadataId(target))
                    .book
                    .toItem()
            }

            ALBUMS.id -> {
                ALBUMS
            }

            ARTISTS.id -> {
                ARTISTS
            }

            else -> {
                null
            }
        }
    }

    suspend fun search(query: String): List<AudioCatalogItem> {
        if (query.isBlank()) return emptyList()
        val result = client.library.search(query, SEARCH_LIMIT)
        return result.audiobooks.map { it.toItem() } +
            result.music.artists.map { it.toItem() } +
            result.music.albums.map { it.toItem() } +
            result.music.tracks.map { it.toItem("album/${it.albumId}") }
    }

    /** Null when nothing can be played, like for a folder. */
    suspend fun select(id: String): AudioSelection? {
        val parts = split(id) ?: return null
        val target = parts.getOrNull(1) ?: return null
        if (parts[0] == "book") return selectBook(MetadataId(target))
        if (parts[0] == "artist") return selectArtist(MetadataId(target))
        val tracks = getTracks(parts).ifEmpty { return null }
        val track = parts.getOrNull(2)
        return if (track == SHUFFLE) {
            AudioSelection.Tracks(tracks, isShuffled = true)
        } else {
            // It can be gone since the list was shown.
            val index = if (track == null) 0 else tracks.indexOfFirst { it.mediaLinkId == MediaLinkId(track) }
            if (index < 0) null else AudioSelection.Tracks(tracks, index)
        }
    }

    /** What the user means by a spoken [query], anything they like when it is blank. */
    suspend fun selectBySearch(query: String): AudioSelection? {
        if (query.isBlank()) return selectAnything()
        val result = client.library.search(query, SEARCH_LIMIT)

        fun matches(title: String) = title.equals(query.trim(), ignoreCase = true)
        val music = result.music
        val artist = music.artists.find { matches(it.name) }
        val album = music.albums.find { matches(it.title) }
        val track = music.tracks.find { matches(it.title) }
        val book = result.audiobooks.find { matches(it.title) }
        return when {
            artist != null -> selectArtist(artist.id)
            album != null -> select("album/${album.id}")
            track != null -> selectTrack(track)
            book != null -> selectBook(book.id)
            music.tracks.isNotEmpty() -> selectTrack(music.tracks.first())
            music.albums.isNotEmpty() -> select("album/${music.albums.first().id}")
            music.artists.isNotEmpty() -> selectArtist(music.artists.first().id)
            result.audiobooks.isNotEmpty() -> selectBook(result.audiobooks.first().id)
            else -> null
        }
    }

    private suspend fun selectAnything(): AudioSelection? {
        val book = getBooks().firstOrNull()?.takeIf { it.isStarted }
        if (book != null) return selectBook(book.id)
        client.musicPlaylists
            .all
            .get()
            .firstOrNull { it.size > 0 }
            ?.let { return select("playlist/${it.id}/$SHUFFLE") }
        val album = findLibraries(MediaKind.MUSIC).firstNotNullOfOrNull { library ->
            client.music
                .getAlbums(library.id, offset = 0, limit = PAGE_SIZE)
                .albums
                .randomOrNull()
        } ?: return null
        return select("album/${album.id}")
    }

    private suspend fun selectTrack(track: MusicTrack): AudioSelection? = select("album/${track.albumId}/${track.mediaLinkId}")

    private suspend fun selectBook(id: MetadataId): AudioSelection? =
        client.audiobooks
            .getBook(id)
            .takeIf { it.parts.isNotEmpty() }
            ?.let(AudioSelection::Book)

    private suspend fun selectArtist(id: MetadataId): AudioSelection? {
        val albums = client.music.getArtist(id).albums
        val tracks = albums.shuffled().take(MAX_ARTIST_ALBUMS).flatMap { client.music.getAlbum(it.id).tracks }
        return if (tracks.isEmpty()) null else AudioSelection.Tracks(tracks, isShuffled = true)
    }

    private suspend fun getTracks(parts: List<String>): List<MusicTrack> {
        val target = parts.getOrNull(1) ?: return emptyList()
        return when (parts[0]) {
            "album" -> client.music.getAlbum(MetadataId(target)).tracks
            "playlist" -> client.musicPlaylists.get(UserListId(target)).tracks
            else -> emptyList()
        }
    }

    private suspend fun findLibraries(kind: MediaKind) = client.library.getLibraries().filter { it.mediaKind == kind }

    /** The content of the only library, or the libraries to choose from. */
    private suspend fun getOfLibraries(
        folder: AudioCatalogItem,
        libraryId: String?,
        load: suspend (LibraryId) -> List<AudioCatalogItem>,
    ): List<AudioCatalogItem> {
        if (libraryId != null) return load(LibraryId(libraryId))
        val libraries = findLibraries(MediaKind.MUSIC)
        return libraries.singleOrNull()?.let { load(it.id) }
            ?: libraries.map { folder.copy(id = "${folder.id}/${it.id}", title = it.name) }
    }

    private suspend fun getAlbums(
        libraryId: LibraryId,
        offset: Int,
    ): List<AudioCatalogItem> {
        val response = client.music.getAlbums(libraryId, offset, PAGE_SIZE)
        return response.albums.map { it.toItem() } + listOfNotNull(ALBUMS.nextPage(libraryId, offset, response.total))
    }

    private suspend fun getArtists(
        libraryId: LibraryId,
        offset: Int,
    ): List<AudioCatalogItem> {
        val response = client.music.getArtists(libraryId, offset, PAGE_SIZE)
        return response.artists.map { it.toItem() } + listOfNotNull(ARTISTS.nextPage(libraryId, offset, response.total))
    }

    private fun AudioCatalogItem.nextPage(
        libraryId: LibraryId,
        offset: Int,
        total: Int,
    ): AudioCatalogItem? {
        val next = offset + PAGE_SIZE
        return if (next < total) copy(id = "$id/$libraryId/$next", title = "More ${title.lowercase()}") else null
    }

    /** Those that the user is listening to come first. */
    private suspend fun getBooks(): List<Audiobook> =
        findLibraries(MediaKind.AUDIOBOOK)
            .flatMap { client.audiobooks.getBooks(it.id).books }
            .sortedWith(
                compareByDescending<Audiobook> { book -> book.progress?.updatedAt?.takeIf { book.isStarted } ?: Instant.DISTANT_PAST }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
            )

    private fun split(id: String): List<String>? = id.split('/').takeIf { parts -> parts.size <= 3 && parts.all(PART::matches) }

    private val List<String>.offset: Int get() = getOrNull(2)?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private val Audiobook.isStarted: Boolean get() = progress?.isFinished == false

    private fun Playlist.toItem() =
        AudioCatalogItem(
            id = "playlist/$id",
            title = name,
            kind = AudioCatalogItem.Kind.PLAYLIST,
            subtitle = if (size == 1) "1 track" else "$size tracks",
            coverId = posterIds.firstOrNull(),
        )

    private fun MusicAlbum.toItem() = AudioCatalogItem("album/$id", title, AudioCatalogItem.Kind.ALBUM, artist, coverId)

    private fun MusicArtist.toItem() = AudioCatalogItem("artist/$id", name, AudioCatalogItem.Kind.ARTIST, coverId = coverId)

    /** @param listId the album or playlist, which goes on after the track. */
    private fun MusicTrack.toItem(listId: String) =
        AudioCatalogItem("$listId/$mediaLinkId", title, AudioCatalogItem.Kind.TRACK, artist, coverId)

    private fun shuffleItem(listId: String) = AudioCatalogItem("$listId/$SHUFFLE", "Shuffle", AudioCatalogItem.Kind.TRACK)

    private fun Audiobook.toItem(): AudioCatalogItem {
        val progress = progress
        return AudioCatalogItem(
            id = "book/$id",
            title = title,
            kind = AudioCatalogItem.Kind.BOOK,
            subtitle = authorNames.ifEmpty { null },
            coverId = coverId,
            completion = when {
                progress == null || duration <= ZERO -> 0.0
                progress.isFinished -> 1.0
                else -> (progress.position / duration).coerceIn(0.0, 1.0)
            },
        )
    }

    companion object {
        const val ROOT_ID = "root"
        private const val SHUFFLE = "shuffle"

        val ROOT = AudioCatalogItem(ROOT_ID, "AnyStream", AudioCatalogItem.Kind.FOLDER)
        private val PLAYLISTS = AudioCatalogItem("playlists", "Playlists", AudioCatalogItem.Kind.PLAYLIST_FOLDER)
        private val ALBUMS = AudioCatalogItem("albums", "Albums", AudioCatalogItem.Kind.ALBUM_FOLDER)
        private val ARTISTS = AudioCatalogItem("artists", "Artists", AudioCatalogItem.Kind.ARTIST_FOLDER)
        private val BOOKS = AudioCatalogItem("audiobooks", "Audiobooks", AudioCatalogItem.Kind.BOOK_FOLDER)

        /** The book that an item stands for, null for everything else. */
        fun bookIdOf(id: String): MetadataId? = id.takeIf { it.startsWith("book/") }?.let { MetadataId(it.removePrefix("book/")) }
    }
}
