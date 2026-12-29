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

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.media.file.FolderKind
import anystream.media.file.TvFileNameParser
import anystream.media.file.folderLabel
import anystream.media.file.seasonBehindTitle
import anystream.metadata.core.LOCAL_IMAGE
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.StoredImage
import anystream.metadata.core.TitleLogos
import anystream.metadata.core.readPicture
import anystream.models.Descriptor
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.notExists
import kotlin.io.path.readBytes

private val TYPES_BY_NAME = mapOf(
    "poster" to ImageType.POSTER,
    "fanart" to ImageType.BACKDROP,
    "clearlogo" to ImageType.LOGO,
    "logo" to ImageType.LOGO,
)
private val EXTENSIONS = listOf("jpg", "jpeg", "png", "webp")

/** Others have a background of their own, or can't be made smaller. */
private const val LOGO_EXTENSION = "png"

/** Gives titles the `poster.jpg`, `fanart.jpg` and `logo.png` next to their files. */
@SingleIn(ServerScope::class)
@Inject
class LocalArtwork(
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val imageStore: MetadataImageStore,
    private val notificationBus: NotificationBus,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val tvParser = TvFileNameParser()
    private val mutex = Mutex()

    /** Reads the pictures in the folders of [links]. A failure only means that they keep those that they have. */
    suspend fun update(links: Collection<MediaLink>) =
        logFailure {
            val roots = libraryDao.fetchLibraryRootDirectories().map { fs.getPath(it.filePath) }
            links
                // The covers of music and audiobooks have other names, see CoverImages.
                .filter { it.metadataId != null && it.descriptor in MEDIA && it.mediaKind !in AUDIO_KINDS }
                .mapNotNull { it.filePath?.let(fs::getPath)?.parent }
                .distinct()
                .flatMap { folder -> foldersBelow(folder, roots.filter(folder::startsWith).maxByOrNull(Path::getNameCount) ?: folder) }
                .distinct()
                .forEach { folder -> updateFolder(folder) }
        }

    /** Forgets the pictures that were next to files in [folder] or below it and are gone. */
    suspend fun removeMissing(folder: String) =
        logFailure {
            mutex.withLock {
                imageStore.findLocal(folder).filter { it.isGone() }.forEach { remove(it) }
            }
        }

    private suspend fun logFailure(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to read the pictures next to media files", e)
        }
    }

    private suspend fun updateFolder(folder: Path) {
        val artwork = withContext(Dispatchers.IO) { findArtwork(folder) }
        if (artwork.isEmpty()) return
        // Files are read and linked at the same time.
        mutex.withLock {
            val owner = findOwner(folder)
            // Seasons have the logo of their show.
            val hasLogo = artwork.containsKey(ImageType.LOGO) && owner != null &&
                metadataDao.find(owner)?.mediaType in TitleLogos.LOGO_TYPES
            artwork.forEach { (type, file) ->
                imageStore.findLocal(file.toString()).filter { it.metadataId != owner }.forEach { remove(it) }
                if (owner != null && (type != ImageType.LOGO || hasLogo)) save(owner, type, file)
            }
        }
    }

    private fun findArtwork(folder: Path): Map<ImageType, Path> {
        val files = try {
            folder.listDirectoryEntries()
        } catch (e: IOException) {
            logger.debug("Can't read {}", folder, e)
            return emptyMap()
        }
        return files
            .filter { it.artworkType != null && it.isRegularFile() }
            .sortedWith(compareBy({ EXTENSIONS.indexOf(it.extension.lowercase()) }, { it.name.lowercase() }))
            .groupBy { it.artworkType!! }
            .mapValues { (_, files) -> files.first() }
    }

    /** The movie, show or season whose folder this is. Null when it has several, or only a part of one. */
    internal suspend fun findOwner(folder: Path): MetadataId? {
        val links = mediaLinkDao
            .findByBasePathAndDescriptors(folder.toString(), MEDIA)
            .filter { it.metadataId != null }
        val title = links
            .map { it.rootMetadataId ?: it.metadataId!! }
            .distinct()
            .singleOrNull()
            ?.let { metadataDao.find(it) } ?: return null
        if (title.mediaType != MediaType.TV_SHOW) return title.id.takeIf { links.any { fs.getPath(it.filePath!!).parent == folder } }

        // The folder of a single episode.
        if (tvParser.parseEpisode(folder.name) != null) return null
        val episodes = metadataDao.findAllByIds(links.map { it.metadataId!! }.distinct()).associateBy { it.id }
        val season = episodes.values.distinctBy { it.parentId }.singleOrNull()
        val label = folderLabel(folder.name, season?.parentIndex ?: UNKNOWN_SEASON)
        if (label?.kind == FolderKind.OTHER) return null
        if (label != null || seasonBehindTitle(folder.name) != null) return season?.parentId
        // The folder of a show has another one below it when it is one that shows are sorted into.
        val hasShowBelow = links.any { link ->
            val number = episodes[link.metadataId]?.parentIndex ?: UNKNOWN_SEASON
            foldersBelow(fs.getPath(link.filePath!!).parent, folder).any { !isPartOfShow(it.name, number) }
        }
        return title.id.takeUnless { hasShowBelow }
    }

    private fun isPartOfShow(
        name: String,
        season: Int,
    ): Boolean = folderLabel(name, season) != null || seasonBehindTitle(name) != null || tvParser.parseEpisode(name) != null

    private suspend fun save(
        owner: MetadataId,
        type: ImageType,
        file: Path,
    ) {
        val others = imageStore.findAll(owner, type).filter { it.localPath != null }
        // Copies of a title can have different pictures, the first one stays.
        if (others.any { it.localPath != file.toString() && it.file.exists() && !it.isGone() }) return
        val bytes = withContext(Dispatchers.IO) {
            val size = file.fileSize()
            val current = others.firstOrNull { it.localPath == file.toString() }
            val isUnchanged = current != null && current.bytes == size &&
                current.path.exists() && file.getLastModifiedTime().toMillis() <= (current.localReadAt ?: 0)
            if (isUnchanged || size > MAX_IMAGE_BYTES) null else file.readBytes()
        } ?: return
        val picture = withContext(Dispatchers.IO) { readPicture(bytes) }
        if (picture == null) {
            logger.info("{} is not a picture that can be used", file)
            return
        }
        if (imageStore.save(owner, type, picture, LOCAL_IMAGE, file.toString()) !is WorkerOutcome.Success) return
        val hash = MetadataImageStore.sha256Hex(bytes)
        others.filter { it.hash != hash }.forEach { imageStore.removeLocal(it) }
        if (others.none { it.hash == hash }) notifyChanged(owner, type)
    }

    private suspend fun remove(image: StoredImage) {
        imageStore.removeLocal(image)
        notifyChanged(image.metadataId, image.type)
    }

    private suspend fun notifyChanged(
        id: MetadataId,
        type: ImageType,
    ) = notificationBus.emit(Notification.MediaImageChanged(id, type, System.currentTimeMillis()))

    private val Path.artworkType: ImageType?
        get() {
            val type = TYPES_BY_NAME[nameWithoutExtension.lowercase()]
            val extensions = if (type == ImageType.LOGO) listOf(LOGO_EXTENSION) else EXTENSIONS
            return type.takeIf { extension.lowercase() in extensions }
        }

    private val StoredImage.file: Path get() = fs.getPath(localPath.orEmpty())

    /**
     * The files of the title were moved away, or only the picture was deleted. Without its folder a disk may only be missing
     * for now, the files on it still belong to the title.
     */
    private suspend fun StoredImage.isGone(): Boolean {
        val folder = file.parent ?: return true
        return withContext(Dispatchers.IO) { file.notExists() && folder.exists() } || !mediaLinkDao.hasMedia(folder.toString(), metadataId)
    }

    /** [folder] and the ones above it that are below [root]. */
    private fun foldersBelow(
        folder: Path,
        root: Path,
    ): List<Path> = generateSequence(folder) { it.parent }.takeWhile { it != root }.toList()

    private companion object {
        val MEDIA = listOf(Descriptor.VIDEO, Descriptor.AUDIO)
        val AUDIO_KINDS = setOf(MediaKind.MUSIC, MediaKind.AUDIOBOOK)
    }
}
