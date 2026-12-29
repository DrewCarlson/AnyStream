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

import anystream.books.mobi.CONVERTER_VERSION
import anystream.books.mobi.convertMobi
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.util.RemovedFiles
import anystream.util.listFiles
import anystream.util.listFolders
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.setLastModifiedTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** How precisely the time is known when a book was read last. */
private val USED_AGAIN_AFTER = 1.days

/**
 * MOBI files as EPUBs, so that every reader can show them. They are made when somebody opens a book and kept in the data
 * folder until it isn't read anymore. The time of a file is when it was used last.
 */
@SingleIn(ServerScope::class)
@Inject
class ConvertedBooks(
    @Named(DATA_PATH) dataPath: Path,
) {
    private val folder = dataPath.resolve("converted-books")

    /** Only one at a time, because the whole text is in memory. */
    private val lock = ReentrantLock()

    /** The EPUB for [file], which is made when there is none yet. */
    internal fun find(file: Path): Path {
        val target = folder.resolve("$CONVERTER_VERSION").resolve("${versionOf(file)}.epub")
        if (!target.exists()) {
            lock.lockInterruptibly()
            try {
                if (!target.exists()) convert(file, target)
            } finally {
                lock.unlock()
            }
        }
        return target
    }

    /** Whether it is there, and used from now on. */
    private fun Path.exists(): Boolean {
        if (!isRegularFile()) return false
        val now = Clock.System.now()
        if (getLastModifiedTime().toMillis() < (now - USED_AGAIN_AFTER).toEpochMilliseconds()) {
            setLastModifiedTime(FileTime.fromMillis(now.toEpochMilliseconds()))
        }
        return true
    }

    private fun convert(
        file: Path,
        target: Path,
    ) = useTemporary { temporary ->
        convertMobi(file, temporary)
        target.parent.createDirectories()
        Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    /** Lets [read] look at the EPUB for [file], which has no pictures but the cover and isn't kept. */
    internal fun <T> preview(
        file: Path,
        read: (Path) -> T,
    ): T =
        useTemporary { temporary ->
            lock.lockInterruptibly()
            try {
                convertMobi(file, temporary, isComplete = false)
            } finally {
                lock.unlock()
            }
            read(temporary)
        }

    private fun <T> useTemporary(block: (Path) -> T): T {
        folder.createDirectories()
        val temporary = Files.createTempFile(folder, "book", ".tmp")
        return try {
            block(temporary)
        } finally {
            temporary.deleteIfExists()
        }
    }

    /** Deletes the files that nobody has used since [olderThan]. They are made again when they are needed. */
    fun removeUnused(olderThan: Instant): RemovedFiles {
        var removed = RemovedFiles()
        for (file in folder.listFiles() + folder.listFolders().flatMap { it.listFiles() }) {
            try {
                if (file.getLastModifiedTime().toMillis() >= olderThan.toEpochMilliseconds()) continue
                val size = file.fileSize()
                if (file.deleteIfExists()) removed += RemovedFiles(1, size)
            } catch (_: IOException) {
                // Tried again the next time.
            }
        }
        return removed
    }
}

/** Another one when the file changes. */
internal fun versionOf(file: Path): String {
    val version = "${file.absolutePathString()}|${file.fileSize()}|${file.getLastModifiedTime().toMillis()}"
    return MessageDigest.getInstance("SHA-256").digest(version.encodeToByteArray()).toHexString()
}
