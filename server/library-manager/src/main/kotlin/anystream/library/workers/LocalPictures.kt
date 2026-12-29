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
package anystream.library.workers

import anystream.db.AudiobookFileDao
import anystream.db.MediaLinkDao
import anystream.db.MusicFileDao
import anystream.di.ServerScope
import anystream.metadata.core.Artwork
import anystream.metadata.core.ArtworkSource
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.readPicture
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.ImageType
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.LOCAL_IMAGE_PREFIX
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.music.CoverImages
import anystream.music.MusicCoverReader
import anystream.util.listFiles
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val MAX_PICTURES = 40
private const val KEY_LENGTH = 32

/** How long and for how many titles the pictures that were found are kept. */
private val MAX_AGE = 1.minutes
private const val MAX_TITLES = 100

private val PICTURE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

/** Folders of a movie or show that only have backgrounds. */
private val BACKDROP_FOLDERS = setOf("extrafanart", "backdrops")

/** Names like `poster`, `Primer (2004)-poster` and `fanart2`. */
private val POSTER_NAME = Regex("(?:^|.*[-_. ])(?:poster|folder|cover|movie|show)[-_. (]*\\d*\\)?", RegexOption.IGNORE_CASE)
private val BACKDROP_NAME = Regex("(?:^|.*[-_. ])(?:fanart|backdrop|background)[-_. (]*\\d*\\)?", RegexOption.IGNORE_CASE)

private val LOGO_NAME = Regex("(?:^|.*[-_. ])(?:clear)?logo[-_. (]*\\d*\\)?", RegexOption.IGNORE_CASE)

/** Like `season01-poster` in the folder of the show. */
private val SEASON_POSTER = Regex("season[-_. ]?(\\d+|specials).*[-_. ]poster", RegexOption.IGNORE_CASE)
private val EPISODE_PICTURE = Regex("(?:[-_. ](?:thumb|poster|landscape))?", RegexOption.IGNORE_CASE)

/** All pictures next to the files of a title, and the cover inside of audio files. [LocalArtwork] shows some of them by itself. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<ArtworkSource>())
@Inject
class LocalPictures(
    private val mediaLinkDao: MediaLinkDao,
    private val musicFiles: MusicFileDao,
    private val audiobookFiles: AudiobookFileDao,
    private val localArtwork: LocalArtwork,
    private val covers: CoverImages,
    private val coverReader: MusicCoverReader,
    private val fs: FileSystem,
) : ArtworkSource {
    private class Picture(
        val file: Path,
        val type: ImageType = ImageType.POSTER,
        /** Whether it is inside of an audio file. */
        val isEmbedded: Boolean = false,
    )

    private class Found(
        val pictures: Map<String, Picture>,
        val time: TimeMark,
    )

    /** The pictures that were found lately by the rest of their addresses, because all of them are loaded one by one. */
    private val found = ConcurrentHashMap<MetadataId, Found>()
    private val findLock = Mutex()

    override suspend fun find(title: Metadata): List<Artwork> =
        findByKey(title).map { (key, picture) ->
            Artwork(ProviderImageSource(LOCAL_IMAGE_PREFIX + key, picture.type), localPath = picture.file.toString()) { load(picture) }
        }

    private suspend fun findByKey(title: Metadata): Map<String, Picture> {
        // Covers that are shown already are stored, see CoverImages.
        val (pictures, shown) = when (title.mediaType) {
            MediaType.MOVIE -> findForMovie(title) to null
            MediaType.TV_SHOW -> findForShow(title) to null
            MediaType.TV_SEASON -> findForSeason(title) to null
            MediaType.TV_EPISODE -> findForEpisode(title) to null
            MediaType.MUSIC_ARTIST -> emptyList<Picture>() to null
            MediaType.MUSIC_ALBUM -> findForAlbum(title) to musicFiles.findCover(title.id)
            MediaType.MUSIC_TRACK -> emptyList<Picture>() to null
            MediaType.AUDIOBOOK -> findForAudiobook(title) to audiobookFiles.findCover(title.id)
            MediaType.BOOK -> findForBook(title) to null
        }
        val byKey = pictures
            .distinctBy { it.file to it.isEmbedded }
            .take(MAX_PICTURES)
            .mapNotNull { picture ->
                val version = covers.versionOf(picture.file)?.takeIf { it != shown } ?: return@mapNotNull null
                keyOf(version) to picture
            }.toMap()
        if (found.size >= MAX_TITLES) found.clear()
        found[title.id] = Found(byKey, TimeSource.Monotonic.markNow())
        return byKey
    }

    private fun keyOf(version: String): String = MetadataImageStore.sha256Hex(version.encodeToByteArray()).take(KEY_LENGTH)

    /** Null when the file was changed since. */
    private suspend fun findLately(
        title: Metadata,
        key: String,
    ): Picture? =
        found[title.id]
            ?.takeIf { it.time.elapsedNow() < MAX_AGE }
            ?.pictures
            ?.get(key)
            ?.takeIf { picture -> covers.versionOf(picture.file)?.let(::keyOf) == key }

    /** One of [find] by the rest of its address. */
    suspend fun load(
        title: Metadata,
        key: String,
    ): ProviderImageBytes? {
        val picture = findLately(title, key)
            ?: findLock.withLock { findLately(title, key) ?: findByKey(title)[key] }
            ?: return null
        val bytes = load(picture) ?: return null
        return withContext(Dispatchers.IO) { readPicture(bytes) }
    }

    private suspend fun load(picture: Picture): ByteArray? {
        if (picture.isEmbedded) return coverReader.read(picture.file)
        return withContext(Dispatchers.IO) {
            try {
                picture.file.takeIf { it.fileSize() <= MAX_IMAGE_BYTES }?.readBytes()
            } catch (_: IOException) {
                null
            }
        }
    }

    private suspend fun findForMovie(movie: Metadata): List<Picture> =
        findVideos(movie.id).flatMap { video ->
            // Without a folder of its own only the names tell whose pictures they are.
            val hasFolder = localArtwork.findOwner(video.parent) == movie.id
            findPictures(video.parent)
                .filter { hasFolder || it.name.startsWith("${video.nameWithoutExtension}-") }
                .mapNotNull { it.toPicture() } + if (hasFolder) findBackdrops(video.parent) else emptyList()
        }

    private suspend fun findForShow(show: Metadata): List<Picture> =
        findFolders(show.id, show.id).flatMap { folder ->
            val named = findPictures(folder).filterNot { SEASON_POSTER.matches(it.nameWithoutExtension) }.mapNotNull { it.toPicture() }
            named + findBackdrops(folder)
        }

    private suspend fun findForSeason(season: Metadata): List<Picture> {
        val showId = season.rootId ?: return emptyList()
        val own = findFolders(showId, season.id).flatMap { findPictures(it) }.filter { POSTER_NAME.matches(it.nameWithoutExtension) }
        val ofShow = findFolders(showId, showId).flatMap { findPictures(it) }.filter { file ->
            val number = SEASON_POSTER.matchEntire(file.nameWithoutExtension)?.groupValues?.get(1)
            number != null && (number.toIntOrNull() ?: 0) == season.index
        }
        return (own + ofShow).map { Picture(it) }
    }

    private suspend fun findForEpisode(episode: Metadata): List<Picture> =
        findVideos(episode.id).flatMap { video ->
            val name = video.nameWithoutExtension
            findPictures(video.parent)
                .filter { it.name.startsWith(name) && EPISODE_PICTURE.matches(it.nameWithoutExtension.removePrefix(name)) }
                .map { Picture(it) }
        }

    private suspend fun findForAlbum(album: Metadata): List<Picture> {
        val files = musicFiles.findByAlbum(album.id)
        val pictures = files
            .map { fs.getPath(it.folder) }
            .distinct()
            .filter { isOnlyTitleIn(it, album.id) }
            .flatMap { findPictures(it) }
        val embedded = files
            .filter { it.tags.hasPicture }
            .minByOrNull { (it.tags.disc ?: 0) * 1_000 + (it.tags.number ?: 0) }
            ?.let { musicFiles.findPath(it.id) }
        return pictures.map { Picture(it) } + listOfNotNull(embedded?.let { Picture(fs.getPath(it), isEmbedded = true) })
    }

    private suspend fun findForAudiobook(book: Metadata): List<Picture> {
        val files = audiobookFiles.findByBook(book.id).sortedBy { it.path }
        val pictures = files
            .map { fs.getPath(it.path).parent }
            .distinct()
            .filter { isOnlyTitleIn(it, book.id) }
            .flatMap { findPictures(it) }
        val embedded = files.firstOrNull { it.tags.hasPicture }
        return pictures.map { Picture(it) } + listOfNotNull(embedded?.let { Picture(fs.getPath(it.path), isEmbedded = true) })
    }

    private suspend fun findForBook(book: Metadata): List<Picture> =
        mediaLinkDao.findByMetadataId(book.id, ContentAccess.All).mapNotNull { it.filePath?.let(fs::getPath) }.flatMap { file ->
            val isOnlyBook = isOnlyTitleIn(file.parent, book.id)
            findPictures(file.parent)
                .filter { isOnlyBook || it.nameWithoutExtension == file.nameWithoutExtension }
                .map { Picture(it) }
        }

    private suspend fun findVideos(id: MetadataId): List<Path> = mediaLinkDao.findByMetadataId(id, ContentAccess.All).videoPaths()

    private fun List<MediaLink>.videoPaths(): List<Path> =
        filter { it.descriptor == Descriptor.VIDEO && it.extraType == null }.mapNotNull { it.filePath?.let(fs::getPath) }

    /** The folders with files of the show that belong to the show or season [ownerId]. */
    private suspend fun findFolders(
        showId: MetadataId,
        ownerId: MetadataId,
    ): List<Path> =
        mediaLinkDao
            .findByRootMetadataIds(listOf(showId), ContentAccess.All)
            .videoPaths()
            .flatMap { listOfNotNull(it.parent, it.parent.parent) }
            .distinct()
            .filter { localArtwork.findOwner(it) == ownerId }

    private suspend fun isOnlyTitleIn(
        folder: Path,
        id: MetadataId,
    ): Boolean = mediaLinkDao.findByBasePath(folder.toString()).all { link -> (link.rootMetadataId ?: link.metadataId ?: id) == id }

    private suspend fun findPictures(folder: Path): List<Path> =
        withContext(Dispatchers.IO) {
            folder
                .listFiles()
                .filter { it.extension.lowercase() in PICTURE_EXTENSIONS }
                .sortedBy { it.name.lowercase() }
        }

    private suspend fun findBackdrops(folder: Path): List<Picture> =
        BACKDROP_FOLDERS.flatMap { findPictures(folder.resolve(it)) }.map { Picture(it, ImageType.BACKDROP) }

    private fun Path.toPicture(): Picture? =
        when {
            BACKDROP_NAME.matches(nameWithoutExtension) -> Picture(this, ImageType.BACKDROP)
            POSTER_NAME.matches(nameWithoutExtension) -> Picture(this)
            LOGO_NAME.matches(nameWithoutExtension) -> Picture(this, ImageType.LOGO)
            else -> null
        }
}
