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

import anystream.db.LibraryDao
import anystream.db.LibraryTitle
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicCatalogDao
import anystream.db.MusicDao
import anystream.db.MusicListenDao
import anystream.db.SearchableContentDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.MusicTrack
import anystream.service.stream.music.LyricsReader
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import java.nio.file.FileSystem
import java.text.Normalizer
import kotlin.time.Clock
import kotlin.time.Instant

private val WHITESPACE = Regex("\\s+")

/** Many apps load them when they start. */
private val NO_FAVORITES =
    subsonicObject("artist" to emptyList<Any>(), "album" to emptyList<Any>(), "song" to emptyList<Any>())

/** The music libraries that a request is about, and what the user can see of them. */
private class Folders(
    val ids: List<LibraryId>,
    val access: ContentAccess,
)

/** Answers what apps ask about the music libraries. */
@SingleIn(ServerScope::class)
@Inject
class SubsonicLibrary(
    private val libraryDao: LibraryDao,
    private val musicDao: MusicDao,
    private val catalogDao: MusicCatalogDao,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val searchDao: SearchableContentDao,
    private val listenDao: MusicListenDao,
    private val lyricsReader: LyricsReader,
    private val titles: SubsonicTitles,
    private val fs: FileSystem,
) {
    /** Null for a [method] that isn't known here. */
    internal suspend fun answer(
        method: String,
        request: SubsonicRequest,
    ): JsonObject? =
        when (method) {
            "getMusicFolders" -> getMusicFolders(request)
            "getGenres" -> getGenres(request)
            "getArtists" -> getArtists(request)
            "getArtist" -> getArtist(request)
            "getAlbum" -> getAlbum(request)
            "getSong" -> getSong(request)
            "getAlbumList2" -> getAlbumList(request)
            "getRandomSongs" -> getRandomSongs(request)
            "getSimilarSongs2" -> getSimilarSongs(request)
            "getStarred2" -> subsonicObject("starred2" to NO_FAVORITES)
            "search3" -> search(request)
            "getLyricsBySongId" -> getLyrics(request)
            "scrobble" -> scrobble(request)
            else -> null
        }

    /** Apps expect numbers, which stay the same as long as no older library is deleted. */
    private suspend fun findLibraries(access: ContentAccess): Map<Int, Library> =
        libraryDao
            .fetchLibraries()
            .filter { it.mediaKind == MediaKind.MUSIC }
            .sortedBy { it.id.value }
            .mapIndexed { index, library -> index + 1 to library }
            .filter { (_, library) -> access.allowsLibrary(library.id) }
            .toMap()

    private suspend fun SubsonicRequest.findFolders(): Folders {
        val libraries = findLibraries(access)
        val id = text("musicFolderId") ?: return Folders(libraries.values.map(Library::id), access)
        val library = id.toIntOrNull()?.let(libraries::get) ?: notFound()
        return Folders(listOf(library.id), access.copy(libraryIds = setOf(library.id)))
    }

    private suspend fun getMusicFolders(request: SubsonicRequest): JsonObject {
        val folders = findLibraries(request.access).map { (id, library) -> subsonicObject("id" to id, "name" to library.name) }
        return subsonicObject("musicFolders" to subsonicObject("musicFolder" to folders))
    }

    private suspend fun getGenres(request: SubsonicRequest): JsonObject {
        val genres = catalogDao.findGenres(request.access).map {
            subsonicObject("value" to it.name, "songCount" to it.trackCount, "albumCount" to it.albumCount)
        }
        return subsonicObject("genres" to subsonicObject("genre" to genres))
    }

    private suspend fun Folders.findArtists(): List<MusicArtist> =
        ids.flatMap { musicDao.findArtists(it, access).artists }.distinctBy(MusicArtist::id)

    private suspend fun getArtists(request: SubsonicRequest): JsonObject {
        val index = request.findFolders().findArtists().groupBy { it.name.findLetter() }.toSortedMap().map { (letter, artists) ->
            subsonicObject("name" to letter, "artist" to titles.describeArtists(artists))
        }
        return subsonicObject("artists" to subsonicObject("ignoredArticles" to "", "index" to index))
    }

    private suspend fun getArtist(request: SubsonicRequest): JsonObject {
        val found = musicDao.findArtist(request.requireId(), request.access) ?: notFound()
        return subsonicObject("artist" to titles.describe(found.artist, titles.describeAlbums(found.albums, request.access)))
    }

    private suspend fun getAlbum(request: SubsonicRequest): JsonObject {
        val found = musicDao.findAlbum(request.requireId(), request.access) ?: notFound()
        return subsonicObject("album" to titles.describeAlbum(found.album, found.tracks, found.genres, request.access))
    }

    private suspend fun findTrack(request: SubsonicRequest): MusicTrack =
        musicDao.findTracksById(listOf(request.requireId()), request.access).singleOrNull() ?: notFound()

    private suspend fun getSong(request: SubsonicRequest): JsonObject =
        subsonicObject("song" to titles.describeTracks(listOf(findTrack(request)), request.access).single())

    private suspend fun getAlbumList(request: SubsonicRequest): JsonObject {
        val folders = request.findFolders()
        val ids = when (val type = request.requireText("type")) {
            "random" -> folders.findAlbums().shuffled()

            "newest" -> folders.findAlbums(LibraryQuery(LibrarySort.ADDED))

            "alphabeticalByName" -> folders.findAlbums()

            "alphabeticalByArtist" -> folders.findAlbums(LibraryQuery(LibrarySort.ARTIST))

            "byYear" -> folders.findAlbums(request.requireYear("fromYear"), request.requireYear("toYear"))

            "byGenre" -> folders.findAlbumsOfGenre(request.requireText("genre"))

            "recent" -> listenDao.find(request.userId, libraryId = null, folders.access).recentAlbums.map(MusicAlbum::id)

            "frequent" -> listenDao.find(request.userId, libraryId = null, folders.access).topAlbums.map(MusicAlbum::id)

            // Music has neither favorites nor ratings.
            "starred", "highest" -> emptyList()

            else -> throw SubsonicException(SubsonicError.GENERIC, "The list type '$type' isn't supported")
        }
        val page = ids.drop(request.number("offset") ?: 0).take(request.count("size", default = 10))
        val albums = titles.describeAlbums(musicDao.findAlbumsById(page), folders.access)
        return subsonicObject("albumList2" to subsonicObject("album" to albums))
    }

    private fun SubsonicRequest.requireYear(name: String): Int =
        requireText(name).toIntOrNull() ?: throw SubsonicException(SubsonicError.GENERIC, "'$name' must be a year")

    private suspend fun Folders.findAlbumTitles(query: LibraryQuery): List<LibraryTitle> {
        ids.singleOrNull()?.let { return metadataDao.findLibraryTitles(MediaType.MUSIC_ALBUM, it, access, query) }
        // The order of several libraries is only known when they are read together, which also finds missing files.
        val playable = ids
            .flatMap { metadataDao.findLibraryTitles(MediaType.MUSIC_ALBUM, it, access) }
            .mapTo(mutableSetOf(), LibraryTitle::id)
        return metadataDao.findLibraryTitles(MediaType.MUSIC_ALBUM, libraryId = null, access, query).filter { it.id in playable }
    }

    private suspend fun Folders.findAlbums(query: LibraryQuery = LibraryQuery()): List<MetadataId> =
        findAlbumTitles(query).map(LibraryTitle::id)

    /** From the newest to the oldest when [from] is after [to]. */
    private suspend fun Folders.findAlbums(
        from: Int,
        to: Int,
    ): List<MetadataId> =
        findAlbumTitles(LibraryQuery(LibrarySort.RELEASED, descending = from > to))
            .filter { it.releasedAt.isBetween(minOf(from, to), maxOf(from, to)) }
            .map(LibraryTitle::id)

    private suspend fun Folders.findAlbumsOfGenre(name: String): List<MetadataId> {
        val genre = catalogDao.findGenres(access).firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return emptyList()
        return findAlbums(LibraryQuery(genre = genre.id))
    }

    private suspend fun getRandomSongs(request: SubsonicRequest): JsonObject {
        val folders = request.findFolders()
        val size = request.count("size", default = 10)
        val from = request.number("fromYear")
        val to = request.number("toYear")
        val ofGenre = request.text("genre")?.let { folders.findAlbumsOfGenre(it).toSet() }
        val albumIds = folders
            .findAlbumTitles(LibraryQuery())
            .filter { (from == null && to == null) || it.releasedAt.isBetween(from ?: Int.MIN_VALUE, to ?: Int.MAX_VALUE) }
            .map(LibraryTitle::id)
            .filter { ofGenre == null || it in ofGenre }
            .shuffled()
            .take(size)
        val tracks = musicDao.findTracksOfAlbums(albumIds, folders.access).shuffled().take(size)
        return subsonicObject("randomSongs" to subsonicObject("song" to titles.describeTracks(tracks, folders.access)))
    }

    private suspend fun getSimilarSongs(request: SubsonicRequest): JsonObject {
        val tracks = listenDao.findMix(request.requireId(), request.userId, request.access).take(request.count("count", default = 50))
        return subsonicObject("similarSongs2" to subsonicObject("song" to titles.describeTracks(tracks, request.access)))
    }

    private suspend fun search(request: SubsonicRequest): JsonObject {
        val folders = request.findFolders()
        val access = folders.access
        val words = request
            .text("query")
            .orEmpty()
            .replace("\"", "")
            .split(WHITESPACE)
            .map { it.trimEnd('*') }
            .filter(String::isNotEmpty)
        val query = words.joinToString(" ", postfix = "*") { "\"$it\"" }

        /** Apps that copy the whole library search for nothing, and get [findAll]. */
        suspend fun findIds(
            type: MediaType,
            name: String,
            findAll: suspend (limit: Int, offset: Int) -> List<MetadataId>,
        ): List<MetadataId> {
            val limit = request.count("${name}Count", default = 20)
            val offset = request.number("${name}Offset") ?: 0
            return when {
                limit == 0 || folders.ids.isEmpty() -> emptyList()
                words.isEmpty() -> findAll(limit, offset)
                else -> searchDao.search(query, type, limit + offset, access).drop(offset)
            }
        }
        val artistIds = findIds(MediaType.MUSIC_ARTIST, "artist") { limit, offset ->
            folders
                .findArtists()
                .drop(offset)
                .take(limit)
                .map(MusicArtist::id)
        }
        val albumIds = findIds(MediaType.MUSIC_ALBUM, "album") { limit, offset -> folders.findAlbums().drop(offset).take(limit) }
        val trackIds = findIds(MediaType.MUSIC_TRACK, "song") { limit, offset -> catalogDao.findTrackIds(access, limit, offset) }
        val result = subsonicObject(
            "artist" to titles.describeArtists(musicDao.findArtistsById(artistIds, access)),
            "album" to titles.describeAlbums(musicDao.findAlbumsById(albumIds), access),
            "song" to titles.describeTracks(musicDao.findTracksById(trackIds, access), access),
        )
        return subsonicObject("searchResult3" to result)
    }

    private suspend fun getLyrics(request: SubsonicRequest): JsonObject {
        val track = findTrack(request)
        val path = mediaLinkDao.findById(track.mediaLinkId, request.access)?.filePath ?: notFound()
        val lyrics = lyricsReader.read(fs.getPath(path))
        val lines = lyrics.lines.map { subsonicObject("start" to it.start?.inWholeMilliseconds, "value" to it.text) }
        val structured = subsonicObject(
            "displayArtist" to track.artist,
            "displayTitle" to track.title,
            // The code for a language that isn't known.
            "lang" to "und",
            "synced" to lyrics.isSynchronized,
            "line" to lines,
        )
        return subsonicObject("lyricsList" to subsonicObject("structuredLyrics" to listOf(structured).filter { lines.isNotEmpty() }))
    }

    /** Apps tell that a track was heard on their own, also later when they were offline. */
    private suspend fun scrobble(request: SubsonicRequest): JsonObject {
        request.requireText("id")
        // Otherwise it has only started.
        if (request.text("submission") == "false") return subsonicObject()
        val now = Clock.System.now()
        val times = request.texts("time")
        val tracks = musicDao.findTracksById(request.ids("id").distinct(), request.access).associateBy(MusicTrack::id)
        request.ids("id").forEachIndexed { index, id ->
            val track = tracks[id] ?: return@forEachIndexed
            val startedAt = times
                .getOrNull(index)
                ?.toLongOrNull()
                ?.let { Instant.fromEpochMilliseconds(it) }
                ?.coerceAtMost(now)
            listenDao.insert(request.userId, track.mediaLinkId, startedAt ?: (now - track.duration), track.duration)
        }
        return subsonicObject()
    }
}

private fun Instant?.isBetween(
    from: Int,
    to: Int,
): Boolean = this != null && toLocalDateTime(TimeZone.UTC).year in from..to

private fun String.findLetter(): String =
    Normalizer
        .normalize(trim(), Normalizer.Form.NFD)
        .firstOrNull()
        ?.takeIf(Char::isLetter)
        ?.uppercase()
        ?: "#"
