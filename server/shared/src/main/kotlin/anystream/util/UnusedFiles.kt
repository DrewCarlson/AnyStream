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
package anystream.util

import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.deleteExisting
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readAttributes
import kotlin.time.Instant

private const val BATCH_SIZE = 500

/** Fewer are always deleted, as most files of a small library can really be unused. */
private const val MANY = 50

private val logger = LoggerFactory.getLogger("anystream.util.UnusedFiles")

data class RemovedFiles(
    val count: Int = 0,
    val bytes: Long = 0,
) {
    operator fun plus(other: RemovedFiles) = RemovedFiles(count + other.count, bytes + other.bytes)
}

/** The [files] that the server made for something in the database, which is found with [key]. */
class StoredFiles<K : Any>(
    val key: K,
    /** Deleted when it becomes empty, like the folders in it. */
    val folder: Path,
    val files: List<Path>,
)

/** It is more likely that the database is the wrong one. */
class TooManyUnusedFilesException(
    val unused: Int,
    val total: Int,
) : Exception("$unused of $total are unused")

/**
 * Deletes those of the [stored] files whose key isn't used.
 *
 * @param olderThan files that were changed later stay, as they can be written before the database knows them.
 * @param allowsMany whether to delete more than half of many files.
 * @param mutex held while files with this key are checked again and deleted.
 * @throws TooManyUnusedFilesException before anything is deleted.
 */
suspend fun <K : Any> removeUnusedFiles(
    stored: Sequence<StoredFiles<K>>,
    olderThan: Instant,
    allowsMany: Boolean,
    mutex: (K) -> Mutex,
    findUsed: suspend (List<K>) -> Set<K>,
): RemovedFiles =
    withContext(IO) {
        var total = 0
        val unused = mutableListOf<StoredFiles<K>>()
        for (batch in stored.chunked(BATCH_SIZE)) {
            ensureActive()
            total += batch.size
            val used = findUsed(batch.map { it.key }.distinct())
            unused.addAll(batch.filter { it.key !in used && it.isOlderThan(olderThan) })
        }
        if (!allowsMany && unused.size >= MANY && unused.size > total / 2) throw TooManyUnusedFilesException(unused.size, total)
        var removed = RemovedFiles()
        for (files in unused) {
            ensureActive()
            mutex(files.key).withLock {
                if (files.key !in findUsed(listOf(files.key)) && files.isOlderThan(olderThan)) {
                    removed += files.delete()
                }
            }
        }
        removed
    }

/** The folders in this one, without links. Empty when it is a link or doesn't exist. */
fun Path.listFolders(): List<Path> = listWithoutLinks().filter { it.isDirectory(NOFOLLOW_LINKS) }

/** The files in this folder, without links. Empty when it is a link or doesn't exist. */
fun Path.listFiles(): List<Path> = listWithoutLinks().filter { it.isRegularFile(NOFOLLOW_LINKS) }

private fun Path.listWithoutLinks(): List<Path> =
    try {
        if (isDirectory(NOFOLLOW_LINKS)) listDirectoryEntries() else emptyList()
    } catch (_: NoSuchFileException) {
        emptyList()
    }

private fun StoredFiles<*>.isOlderThan(time: Instant): Boolean =
    files.all { file ->
        try {
            val attributes = file.readAttributes<BasicFileAttributes>(NOFOLLOW_LINKS)
            attributes.isRegularFile && attributes.lastModifiedTime().toMillis() < time.toEpochMilliseconds()
        } catch (_: IOException) {
            false
        }
    }

private fun StoredFiles<*>.delete(): RemovedFiles {
    var removed = RemovedFiles()
    for (file in files) {
        try {
            val size = file.fileSize()
            file.deleteExisting()
            removed += RemovedFiles(1, size)
        } catch (e: IOException) {
            // Tried again the next time.
            logger.warn("Failed to delete {}", file, e)
        }
    }
    files.map { it.parent }.distinct().forEach { parent ->
        for (directory in generateSequence(parent) { it.parent }.takeWhile { it.startsWith(folder) }) {
            if (!directory.deleteIfEmpty()) break
        }
    }
    return removed
}

private fun Path.deleteIfEmpty(): Boolean =
    try {
        deleteExisting()
        true
    } catch (_: IOException) {
        false
    }
