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
package anystream.books

import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.util.RemovedFiles
import anystream.util.listFiles
import anystream.util.listFolders
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** Only these are drawn, so that nobody can fill the disk. */
private val WIDTHS = listOf(1280, 1920)

private const val MAX_BYTES = 1_000_000_000L

/** What stays when there is too much, so that not every page has to look for old ones. */
private const val KEPT_SHARE = 0.9
private const val MAX_CONCURRENT = 2

/** Nobody waits for the last of more pages. */
private const val MAX_WAITING = 50

private const val BATCH_SIZE = 500

/** How precisely the time is known when a page was seen last. */
private val USED_AGAIN_AFTER = 1.hours

private val PAGE_NAME = Regex("[0-9a-f]{64}-\\d+-\\d+\\.jpg")
private val TEMPORARY_NAME = Regex("page\\d+\\.tmp")

/**
 * The pages of PDF files as pictures. They are drawn when somebody reads them and kept in the data folder until they aren't read
 * anymore or there are too many. The time of a picture is when it was used last.
 */
@SingleIn(ServerScope::class)
class PdfPages internal constructor(
    dataPath: Path,
    private val maxBytes: Long,
    private val draw: (file: Path, page: Int, width: Int) -> ByteArray?,
) {
    @Inject
    constructor(
        @Named(DATA_PATH) dataPath: Path,
    ) : this(dataPath, MAX_BYTES, { file, page, width -> PdfFile.drawPage(file, page, width) })

    private class Picture(
        val file: Path,
        val page: Int,
        val width: Int,
        val target: Path,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val folder = dataPath.resolve("pdf-pages")
    private val scope = CoroutineScope(SupervisorJob() + IO)
    private val permits = Semaphore(MAX_CONCURRENT)
    private val drawing = ConcurrentHashMap<Path, Deferred<ByteArray?>>()
    private val folderMutex = Mutex()

    /** Of all pictures, null until they were counted. */
    private var storedBytes: Long? = null

    /**
     * Null when there is no such page.
     *
     * @param id of the [file].
     * @param width at least, as long as it isn't larger than any that is drawn.
     * @throws BookException when the page can't be drawn.
     */
    suspend fun read(
        id: MediaLinkId,
        file: Path,
        page: Int,
        width: Int,
    ): BookResource? {
        val picture = withContext(IO) { find(id, file, page, width) }
        val bytes = withContext(IO) { readStored(picture) } ?: draw(picture).await()
        if (bytes != null) drawAhead(id, picture)
        return bytes?.let { BookResource(it, "image/jpeg") }
    }

    private fun find(
        id: MediaLinkId,
        file: Path,
        page: Int,
        width: Int,
    ): Picture {
        val size = WIDTHS.firstOrNull { it >= width } ?: WIDTHS.last()
        val pages = folder.resolve(id.value).normalize()
        if (pages.parent != folder.normalize()) throw BookException("The file can't be read")
        val version = try {
            versionOf(file)
        } catch (e: IOException) {
            throw BookException("Couldn't read the file", e)
        }
        return Picture(file, page, size, pages.resolve("$version-$page-$size.jpg"))
    }

    /** Several can ask for the same page, which is only drawn once. */
    private fun draw(picture: Picture): Deferred<ByteArray?> {
        if (drawing.size >= MAX_WAITING) throw BookException("Too many pages are being drawn")
        val result = drawing.computeIfAbsent(picture.target) {
            scope.async(start = CoroutineStart.LAZY) {
                permits.withPermit {
                    readStored(picture)
                        ?: runInterruptible { draw(picture.file, picture.page, picture.width) }?.also { store(it, picture.target) }
                }
            }
        }
        result.invokeOnCompletion { drawing.remove(picture.target, result) }
        result.start()
        return result
    }

    /** The next page is usually the next one that is read, but nobody waits for it yet. */
    private suspend fun drawAhead(
        id: MediaLinkId,
        picture: Picture,
    ) {
        if (drawing.values.any { !it.isCompleted }) return
        try {
            val next = withContext(IO) { find(id, picture.file, picture.page + 1, picture.width).takeIf { !Files.exists(it.target) } }
            if (next != null) draw(next)
        } catch (_: BookException) {
            // Whoever wants to read it is told why.
        }
    }

    private fun readStored(picture: Picture): ByteArray? =
        try {
            val bytes = picture.target.readBytes()
            val now = Clock.System.now()
            if (picture.target.getLastModifiedTime().toMillis() < (now - USED_AGAIN_AFTER).toEpochMilliseconds()) {
                picture.target.setLastModifiedTime(FileTime.fromMillis(now.toEpochMilliseconds()))
            }
            bytes.takeIf { it.isNotEmpty() }
        } catch (_: IOException) {
            // It was never drawn, or was just deleted.
            null
        }

    /** Whoever reads the page gets it in any case. */
    private suspend fun store(
        bytes: ByteArray,
        target: Path,
    ) = folderMutex.withLock {
        try {
            target.parent.createDirectories()
            val temporary = Files.createTempFile(folder, "page", ".tmp")
            try {
                temporary.writeBytes(bytes)
                Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                temporary.deleteIfExists()
            }
            storedBytes = storedBytes?.plus(bytes.size) ?: findStored().sumOf { it.size }
            if (storedBytes!! > maxBytes) removeOldest()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            logger.warn("Failed to keep a page of a PDF", e)
        }
    }

    private class Stored(
        val file: Path,
        val size: Long,
        val usedAt: Long,
    )

    /** Only what was drawn, nothing else that somebody has put here. */
    private fun findStored(folders: List<Path> = folder.listFolders()): List<Stored> =
        folders.flatMap { it.listFiles() }.filter { PAGE_NAME.matches(it.name) }.mapNotNull { file ->
            try {
                Stored(file, file.fileSize(), file.getLastModifiedTime().toMillis())
            } catch (_: IOException) {
                null
            }
        }

    private fun removeOldest() {
        val stored = findStored().sortedBy { it.usedAt }
        var bytes = stored.sumOf { it.size }
        for (file in stored) {
            if (bytes <= maxBytes * KEPT_SHARE) break
            bytes -= file.delete().bytes
        }
        storedBytes = bytes
    }

    /**
     * Deletes the pages that nobody has seen since [olderThan], and those of files that [findExisting] doesn't return. They are drawn
     * again when they are needed.
     */
    suspend fun removeUnused(
        olderThan: Instant,
        findExisting: suspend (List<MediaLinkId>) -> Set<MediaLinkId>,
    ): RemovedFiles {
        val folders = folder.listFolders()
        val existing = folders
            .map { MediaLinkId(it.name) }
            .chunked(BATCH_SIZE)
            .flatMap { findExisting(it) }
            .toSet()
        return folderMutex.withLock {
            var removed = RemovedFiles()
            for (pages in folders) {
                val isGone = MediaLinkId(pages.name) !in existing
                findStored(listOf(pages))
                    .filter { isGone || it.usedAt < olderThan.toEpochMilliseconds() }
                    .forEach { removed += it.delete() }
                try {
                    pages.deleteExisting()
                } catch (_: IOException) {
                    // Something is still in it.
                }
            }
            folder.listFiles().filter { TEMPORARY_NAME.matches(it.name) }.forEach { file ->
                try {
                    val temporary = Stored(file, file.fileSize(), file.getLastModifiedTime().toMillis())
                    if (temporary.usedAt < olderThan.toEpochMilliseconds()) removed += temporary.delete()
                } catch (_: IOException) {
                    // Tried again the next time.
                }
            }
            storedBytes = null
            removed
        }
    }

    private fun Stored.delete(): RemovedFiles =
        try {
            if (file.deleteIfExists()) RemovedFiles(1, size) else RemovedFiles()
        } catch (_: IOException) {
            RemovedFiles()
        }
}
