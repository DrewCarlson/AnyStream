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

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.library.watcher.FileSystemWatcher
import anystream.media.file.foldersBelow
import anystream.metadata.nfo.MAX_NFO_BYTES
import anystream.metadata.nfo.NfoKind
import anystream.metadata.nfo.NfoMetadata
import anystream.metadata.nfo.isUnchangedNfo
import anystream.metadata.nfo.renderNfo
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.Metadata
import anystream.models.MetadataId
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
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.ReadOnlyFileSystemException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes

/**
 * Writes what is known about titles to NFO files next to their media, for the libraries where that is turned on. Only files
 * that it wrote itself and that nobody changed since are replaced, and nothing is ever deleted.
 */
@SingleIn(ServerScope::class)
@Inject
class NfoExporter(
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val nfoMetadata: NfoMetadata,
    private val localArtwork: LocalArtwork,
    private val watcher: FileSystemWatcher,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Held for one file at a time, an edit must not wait for a whole library. */
    private val mutex = Mutex()

    /** Writes the files of the movie or show [id] and everything that belongs to it. */
    suspend fun write(id: MetadataId) = write(mediaLinkDao.findByRootMetadataIds(listOf(id), ContentAccess.All), onlyMissing = false)

    /** Writes only the files about the [title], not those of the episodes of a show. */
    suspend fun writeEdited(title: Metadata) {
        val links = mediaLinkDao.findByRootMetadataIds(listOf(title.rootId ?: title.id), ContentAccess.All)
        write(links, onlyMissing = false, title.id)
    }

    /**
     * Writes the files next to [links] and those of their seasons and shows.
     *
     * @param only the title to write files for, null for all of them.
     */
    suspend fun write(
        links: Collection<MediaLink>,
        onlyMissing: Boolean,
        only: MetadataId? = null,
    ) {
        try {
            withContext(Dispatchers.IO) { writeFiles(links.filter { it.isTitleFile && it.metadataId != null }, onlyMissing, only) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to write NFO files", e)
        }
    }

    private suspend fun writeFiles(
        links: List<MediaLink>,
        onlyMissing: Boolean,
        only: MetadataId?,
    ) {
        if (links.isEmpty()) return
        val directories = libraryDao.fetchLibraryRootDirectories()
        val libraries = directories.map { it.libraryId }.distinct().filter { nfoMetadata.isWritten(it) }
        val roots = directories.associate { fs.getPath(it.filePath) to (it.libraryId in libraries) }
        links
            .groupBy { link -> roots.keys.filter(fs.getPath(link.filePath!!)::startsWith).maxByOrNull(Path::getNameCount) }
            .forEach { (root, linksInRoot) -> if (root != null && roots.getValue(root)) Export(root, onlyMissing, only).write(linksInRoot) }
    }

    private inner class Export(
        private val root: Path,
        private val onlyMissing: Boolean,
        private val only: MetadataId?,
    ) {
        /** Those that were there before. */
        private val existingFiles = mutableMapOf<Path, Map<String, Path>>()

        private var hasFailed = false

        /** One folder that can't be written to doesn't stop the others. */
        private inline fun attempt(write: () -> Unit) {
            try {
                write()
            } catch (e: IOException) {
                reportFailure(e)
            } catch (e: ReadOnlyFileSystemException) {
                reportFailure(e)
            }
        }

        /** Most often all folders are read-only, then it is the same for all of them. */
        private fun reportFailure(e: Exception) {
            if (!hasFailed) logger.warn("Failed to write NFO files in {}: {}", root, e.toString())
            hasFailed = true
        }

        private fun existingIn(folder: Path): Map<String, Path> = existingFiles.getOrPut(folder) { nfoFilesIn(folder) }

        suspend fun write(links: List<MediaLink>) {
            // A file that is missing for now has no folder to write to.
            val files = links.associateBy { fs.getPath(it.filePath!!) }.filterKeys { it.exists() }
            for ((file, link) in files) {
                if (onlyMissing && file.nfoName in existingIn(file.parent)) continue
                val ids = listOf(link.metadataId!!) + mediaLinkDao.findAdditionalEpisodeIds(link.id)
                if (only == null || only in ids) attempt { findTarget(file, link)?.let { writeFile(it, ids) } }
            }
            files
                .filterValues { it.mediaKind == MediaKind.TV }
                .keys
                .flatMap { it.foldersBelow(root) }
                .distinct()
                .forEach { folder -> attempt { writeOwner(folder) } }
        }

        /** Null when there is no place for the file, or another one tells about the movie already. */
        private suspend fun findTarget(
            file: Path,
            link: MediaLink,
        ): Path? {
            val folder = file.parent
            val isMovie = link.mediaKind == MediaKind.MOVIE
            if (isMovie && existingIn(folder)[MOVIE_NFO]?.let { readNfo(it).isOwn } == false) return null
            if (file.nfoName != null) return folder.resolve("${file.nameWithoutExtension}.nfo")
            val isOnlyMovie = isMovie && folder != root && localArtwork.findOwner(folder) == link.metadataId
            return if (isOnlyMovie) folder.resolve(MOVIE_NFO) else null
        }

        private suspend fun writeOwner(folder: Path) {
            val existing = existingIn(folder)
            if (onlyMissing && (SHOW_NFO in existing || SEASON_NFO in existing)) return
            val owner = localArtwork.findOwner(folder) ?: return
            if (only != null && only != owner) return
            val name = when (nfoMetadata.describe(owner)?.kind) {
                NfoKind.SHOW -> SHOW_NFO
                NfoKind.SEASON -> SEASON_NFO
                else -> return
            }
            writeFile(folder.resolve(name), listOf(owner))
        }

        private suspend fun writeFile(
            file: Path,
            ids: List<MetadataId>,
        ) = mutex.withLock {
            val exists = file.exists(NOFOLLOW_LINKS)
            if (exists && (onlyMissing || !file.isReplaceable())) return@withLock
            // The name can be written in another way.
            val existing = existingIn(file.parent)[file.name.lowercase()]
            if (existing != null && existing != file) return@withLock
            // A folder can be a link to somewhere else.
            if (!file.parent.toRealPath().startsWith(root.toRealPath())) return@withLock
            // Another file next to a copy of the title tells about it.
            if (nfoMetadata.findAll(ids).isNotEmpty()) return@withLock

            val content = renderNfo(ids.mapNotNull { nfoMetadata.describe(it) }.ifEmpty { return@withLock })
            if (!exists) {
                watcher.ignore(file)
                create(file, content)
            } else if (!file.readBytes().contentEquals(content)) {
                replace(file, content)
            }
        }
    }

    private fun Path.isReplaceable(): Boolean = isRegularFile(NOFOLLOW_LINKS) && fileSize() <= MAX_NFO_BYTES && isUnchangedNfo(readBytes())

    /** Fails when there is a file by now. */
    private fun create(
        file: Path,
        content: ByteArray,
    ) {
        val output = Files.newOutputStream(file, CREATE_NEW, WRITE)
        try {
            output.use { it.write(content) }
        } catch (e: IOException) {
            file.deleteIfExists()
            throw e
        }
    }

    private fun replace(
        file: Path,
        content: ByteArray,
    ) {
        val temporary = file.resolveSibling(".${file.name}.anystream-tmp")
        watcher.ignore(file)
        watcher.ignore(temporary)
        // One that is left of a crash.
        temporary.deleteIfExists()
        create(temporary, content)
        try {
            if (file.isReplaceable()) Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            temporary.deleteIfExists()
        }
    }
}
