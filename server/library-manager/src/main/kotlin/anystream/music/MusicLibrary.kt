/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MusicDetailsDao
import anystream.db.MusicFile
import anystream.db.MusicFileDao
import anystream.db.MusicTitle
import anystream.db.normalizeName
import anystream.di.ServerScope
import anystream.models.Directory
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.name

/** Where a file belongs to. */
data class MusicPlace(
    val trackId: MetadataId,
    val albumId: MetadataId,
)

sealed interface MusicFileResult {
    data class Added(
        val place: MusicPlace,
    ) : MusicFileResult

    /** The file was renamed or removed while it was read, another job reads it again. */
    data object Outdated : MusicFileResult

    data object Unreadable : MusicFileResult
}

/** Groups the files of music libraries into tracks, albums and artists. */
@SingleIn(ServerScope::class)
@Inject
class MusicLibrary(
    private val dao: MusicFileDao,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val reader: MusicTagReader,
    private val covers: MusicCovers,
    private val details: MusicDetailsDao,
    private val fs: FileSystem,
) {
    /** Files of one album are read at the same time. */
    private val lock = Mutex()

    /** Read the tags of [link] and link it to its track, which replaces another one that it had before. */
    suspend fun add(link: MediaLink): MusicFileResult {
        val path = link.filePath?.let(fs::getPath) ?: return MusicFileResult.Unreadable
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return MusicFileResult.Outdated
        val tags = reader.read(path, libraryDao.findFolderNames(path, directory)) ?: return MusicFileResult.Unreadable
        val folder = path.parent.let { if (discOf(it.name) == null) it else it.parent ?: it }.toString()
        val file = MusicFile(
            id = link.id,
            folder = folder,
            album = normalizeName(tags.album),
            artist = normalizeName(mainArtist(tags.artist)).takeIf { tags.albumArtist == null },
            albumArtist = "",
            tags = tags,
        )
        val place = lock.withLock {
            // A part of it would leave tracks without files behind.
            withContext(NonCancellable) { place(link, file, directory.libraryId) }
        } ?: return MusicFileResult.Outdated
        covers.update(place.albumId, folder, path.takeIf { tags.hasPicture })
        return MusicFileResult.Added(place)
    }

    /** Looks for changed covers at or below [directory]. */
    suspend fun refreshCovers(directory: Directory) = covers.refresh(directory.filePath)

    /**
     * Fills the gaps that the tags leave with what was found online.
     *
     * @param replaces whether everything can be that of another album before.
     */
    suspend fun fillDetails(
        albumId: MetadataId,
        replaces: Boolean = false,
    ) = lock.withLock {
        withContext(NonCancellable) { details.fillAlbum(albumId, dao.findByAlbum(albumId).map(MusicFile::tags), replaces) }
    }

    private suspend fun place(
        link: MediaLink,
        file: MusicFile,
        libraryId: LibraryId,
    ): MusicPlace? {
        val current = mediaLinkDao.findById(link.id)?.takeIf { it.filePath == link.filePath } ?: return null
        val old = dao.find(link.id)
        val grouped = file.copy(albumArtist = albumArtistOf(file))
        if (file.artist != null) keepAlbum(dao.findOthers(file.folder, file.album, grouped.albumArtist), grouped, libraryId)
        val place = move(grouped, current, libraryId) ?: return null
        regroup(file.folder, file.album, libraryId)
        if (old != null) {
            if (old.artist != null && (old.folder != file.folder || old.album != file.album || file.artist == null)) {
                regroup(old.folder, old.album, libraryId)
            }
        }
        // What the old tags said about the album is gone, and genres in new ones replace those that were found online.
        val hasFoundGenres = details
            .find(place.albumId)
            ?.genres
            .orEmpty()
            .isNotEmpty()
        if (old != null || hasFoundGenres) details.fillAlbum(place.albumId, dao.findByAlbum(place.albumId).map(MusicFile::tags))
        return place
    }

    /** The one in the tags, or the one that all files of the album have in common. */
    private suspend fun albumArtistOf(file: MusicFile): String {
        file.tags.albumArtist?.let { return normalizeName(it) }
        val artist = checkNotNull(file.artist)
        val others = dao.findArtists(file.folder, file.album, without = file.id)
        return if (others.all { it == artist }) artist else normalizeName(VARIOUS_ARTISTS)
    }

    /** Moves the files of an album that got its second artist or lost it. */
    private suspend fun regroup(
        folder: String,
        album: String,
        libraryId: LibraryId,
    ) {
        val artists = dao.findArtists(folder, album)
        val albumArtist = artists.singleOrNull() ?: if (artists.isEmpty()) return else normalizeName(VARIOUS_ARTISTS)
        val others = dao.findOthers(folder, album, albumArtist)
        others.firstOrNull()?.let { keepAlbum(others, it.copy(albumArtist = albumArtist), libraryId) }
        others.forEach { other ->
            // Its own job still has to read a file that was renamed, which would be forgotten here.
            val link = mediaLinkDao.findById(other.id)?.takeIf { it.renamedAt == null } ?: return@forEach
            move(other.copy(albumArtist = albumArtist), link, libraryId)
        }
    }

    /** When all files of an album get the artist of [file], it stays the same one, with what users have changed. */
    private suspend fun keepAlbum(
        others: List<MusicFile>,
        file: MusicFile,
        libraryId: LibraryId,
    ) {
        val albumId = others.mapNotNull { mediaLinkDao.findById(it.id)?.rootMetadataId }.distinct().singleOrNull() ?: return
        val moving = others.map { it.id } + file.id
        if (dao.findByAlbum(albumId).any { it.id !in moving }) return
        dao.changeArtist(albumId, findArtist(file, libraryId))
    }

    private suspend fun move(
        file: MusicFile,
        link: MediaLink,
        libraryId: LibraryId,
    ): MusicPlace? {
        val place = findPlace(file, libraryId)
        val isUpdated = mediaLinkDao.updateMetadataIds(
            MediaLinkMetadataUpdate(link.id, place.trackId, place.albumId, filePath = link.filePath),
        )
        if (!isUpdated) {
            dao.removeUnused(place.trackId, place.albumId)
            return null
        }
        dao.save(file)
        dao.addGenres(place.albumId, file.tags.genres)
        val oldTrackId = link.metadataId
        val oldAlbumId = link.rootMetadataId
        if (oldTrackId != null && oldAlbumId != null && oldTrackId != place.trackId) dao.removeUnused(oldTrackId, oldAlbumId)
        return place
    }

    private suspend fun findArtist(
        file: MusicFile,
        libraryId: LibraryId,
    ): MetadataId {
        val isVarious = file.albumArtist == normalizeName(VARIOUS_ARTISTS)
        return dao.findOrCreate(
            MusicTitle(
                key = "artist/$libraryId/${file.albumArtist}",
                type = MediaType.MUSIC_ARTIST,
                title = if (isVarious) VARIOUS_ARTISTS else file.tags.albumArtist ?: mainArtist(file.tags.artist),
            ),
        )
    }

    private suspend fun findPlace(
        file: MusicFile,
        libraryId: LibraryId,
    ): MusicPlace {
        val tags = file.tags
        val artistId = findArtist(file, libraryId)
        // Files that tell nothing about their album only belong together when they are in the same folder.
        val release = tags.releaseId ?: file.album.takeUnless { tags.album == UNKNOWN_ALBUM } ?: file.folder
        val albumId = dao.findOrCreate(
            MusicTitle(
                key = "album/$artistId/${normalizeName(release)}",
                type = MediaType.MUSIC_ALBUM,
                title = tags.album,
                artist = dao.findArtistName(artistId),
                parentId = artistId,
                year = tags.year,
            ),
        )
        // Without guests it is called like that of the album, which a user can have changed.
        val isByAlbumArtist = normalizeName(tags.artist) == file.albumArtist
        val trackArtist = dao.findArtistName(albumId).takeIf { isByAlbumArtist } ?: tags.artist
        val trackId = dao.findOrCreate(
            MusicTitle(
                key = "track/$albumId/${tags.disc ?: ""}/${tags.number ?: ""}/${normalizeName(tags.title)}",
                type = MediaType.MUSIC_TRACK,
                title = tags.title,
                artist = trackArtist,
                rootId = albumId,
                parentId = albumId,
                disc = tags.disc,
                number = tags.number,
                duration = tags.duration,
            ),
        )
        return MusicPlace(trackId, albumId)
    }
}

/** The names of the folders from the root of the library to the file [path] in [directory]. */
internal suspend fun LibraryDao.findFolderNames(
    path: Path,
    directory: Directory,
): List<String> {
    val root = fetchLibraryRootDirectories(directory.libraryId)
        .map { path.fileSystem.getPath(it.filePath) }
        .filter(path::startsWith)
        .maxByOrNull(Path::getNameCount) ?: return emptyList()
    return root.relativize(path.parent).map(Path::name).filter(String::isNotEmpty)
}
