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
package anystream.acquisition.importing

import anystream.di.ServerScope
import anystream.util.moveWithoutReplacing
import com.sun.nio.file.ExtendedOpenOption
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.text.Normalizer
import kotlin.io.path.createDirectory
import kotlin.time.TimeSource

private const val COPY_BYTES = 1024 * 1024
private const val COMPARE_BYTES = 4 * 1024 * 1024
private const val MAX_BLOCK_BYTES = 1024 * 1024

/** The disks rest for this part of the time that they have worked. */
private const val COMPARE_PAUSE = 3

/** All that an import writes into a library by itself. Every function throws an [IOException] when it can't be done. */
interface FileOperations {
    /** Fails when there is a file at [target]. */
    suspend fun link(
        target: Path,
        source: Path,
    )

    /**
     * Returns once everything is on the disk, with the time of the [source]. Fails when there is a file at [target].
     *
     * @param onBytes is told after each part how much was copied since the last one. What it throws ends the copy.
     */
    suspend fun copy(
        source: Path,
        target: Path,
        onBytes: suspend (Long) -> Unit = {},
    )

    /**
     * Reads both files completely and compares every byte, slowly enough for others to use the disks meanwhile. The [copy] is
     * read from its disk instead of the memory of the system where that allows it. Disks and file systems can still answer from
     * a cache of their own.
     *
     * @param onBytes is told after each part how much was compared since the last one. What it throws ends it.
     */
    suspend fun hasSameContent(
        source: Path,
        copy: Path,
        onBytes: suspend (Long) -> Unit = {},
    ): Boolean

    /** In the same folder. Fails when there is a file at [target]. */
    suspend fun rename(
        source: Path,
        target: Path,
    )

    suspend fun delete(file: Path)

    /** In a folder that is there. */
    suspend fun createFolder(folder: Path)

    /** On the disk of an existing [folder]. */
    suspend fun findFreeBytes(folder: Path): Long

    /**
     * Whether both paths lead to the same entry of the same folder, like through two mounts of a container, so that moving one
     * moves the other. Hard links of a file are entries of their own.
     */
    suspend fun isSameEntry(
        first: Path,
        second: Path,
    ): Boolean
}

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<FileOperations>(),
)
@Inject
class DiskFileOperations : FileOperations {
    override suspend fun link(
        target: Path,
        source: Path,
    ) {
        run {
            try {
                Files.createLink(target, source)
            } catch (e: UnsupportedOperationException) {
                throw IOException("The disk doesn't support hard links", e)
            }
        }
    }

    override suspend fun copy(
        source: Path,
        target: Path,
        onBytes: suspend (Long) -> Unit,
    ) {
        run { FileChannel.open(source, READ) }.use { from ->
            run { FileChannel.open(target, WRITE, CREATE_NEW) }.use { to ->
                val buffer = ByteBuffer.allocateDirect(COPY_BYTES)
                while (true) {
                    val count = run {
                        buffer.clear()
                        while (buffer.hasRemaining() && from.read(buffer) >= 0) Unit
                        buffer.flip()
                        val count = buffer.remaining()
                        while (buffer.hasRemaining()) to.write(buffer)
                        count
                    }
                    if (count == 0) break
                    onBytes(count.toLong())
                }
                run { to.force(true) }
            }
        }
        run { Files.setLastModifiedTime(target, Files.getLastModifiedTime(source)) }
    }

    override suspend fun hasSameContent(
        source: Path,
        copy: Path,
        onBytes: suspend (Long) -> Unit,
    ): Boolean {
        val size = run { Files.size(copy) }
        if (run { Files.size(source) } != size) return false
        run { FileChannel.open(copy, READ).use { it.force(true) } }
        run { FileReader(source) }.use { original ->
            run { FileReader(copy) }.use { copied ->
                var position = 0L
                while (position < size) {
                    val start = TimeSource.Monotonic.markNow()
                    val count = run {
                        val expected = original.read(position)
                        val found = copied.read(position)
                        if (expected.hasRemaining() && expected == found) expected.remaining() else 0
                    }
                    if (count == 0) return false
                    position += count
                    onBytes(count.toLong())
                    delay(start.elapsedNow() / COMPARE_PAUSE)
                }
            }
        }
        return true
    }

    override suspend fun rename(
        source: Path,
        target: Path,
    ) {
        run {
            moveWithoutReplacing(source, target)
            // Else the file could be back under its old name after a power failure. Not every system can do that.
            try {
                FileChannel.open(target.parent, READ).use { it.force(true) }
            } catch (_: IOException) {
            }
        }
    }

    override suspend fun delete(file: Path) {
        run { Files.deleteIfExists(file) }
    }

    override suspend fun createFolder(folder: Path) {
        run { folder.createDirectory() }
    }

    override suspend fun findFreeBytes(folder: Path): Long = run { Files.getFileStore(folder).usableSpace }

    override suspend fun isSameEntry(
        first: Path,
        second: Path,
    ): Boolean =
        run {
            val path = first.toRealPath()
            val other = second.toRealPath()
            path == other || (hasSameName(path, other) && Files.isSameFile(path, other) && Files.isSameFile(path.parent, other.parent))
        }

    private suspend fun <T> run(action: () -> T): T = runInterruptible(Dispatchers.IO, action)
}

/** Reads a file in parts, from the disk itself where that is possible. */
private class FileReader(
    private val path: Path,
) : AutoCloseable {
    private val blockSize = findBlockSize()
    private val buffer = ByteBuffer.allocateDirect(COMPARE_BYTES + MAX_BLOCK_BYTES).alignedSlice(blockSize ?: 1)
    private var isDirect = true
    private var channel = openDirect() ?: openNormally()

    private fun findBlockSize(): Int? =
        try {
            // What is read directly has to begin and end with a block, on the disk and in the memory.
            Files
                .getFileStore(path)
                .blockSize
                .takeIf { it in 1..MAX_BLOCK_BYTES && it.countOneBits() == 1 }
                ?.toInt()
        } catch (_: IOException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }

    /** Null when the file system doesn't support it. */
    private fun openDirect(): FileChannel? {
        if (blockSize == null) return null
        return try {
            FileChannel.open(path, READ, ExtendedOpenOption.DIRECT)
        } catch (_: IOException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }
    }

    private fun openNormally(): FileChannel {
        isDirect = false
        return FileChannel.open(path, READ)
    }

    /** What is at the [position], valid until the next call. It's only shorter at the end of the file. */
    fun read(position: Long): ByteBuffer =
        try {
            fill(position)
        } catch (e: ClosedByInterruptException) {
            throw e
        } catch (e: IOException) {
            if (!isDirect) throw e
            // Some file systems only refuse it when something is read.
            channel.close()
            channel = openNormally()
            fill(position)
        }

    private fun fill(position: Long): ByteBuffer {
        buffer.clear().limit(COMPARE_BYTES)
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, position + buffer.position())
            // The file can end in the middle of a block, and nothing can be read directly from there.
            if (count < 0 || position + buffer.position() >= channel.size()) break
        }
        return buffer.flip()
    }

    override fun close() = channel.close()
}

/** Some disks don't tell upper from lower case, or change how letters with accents are written. */
internal fun hasSameName(
    first: Path,
    second: Path,
): Boolean = isSameSpelling(first.fileName.toString(), second.fileName.toString())

internal fun isSameSpelling(
    first: String,
    second: String,
): Boolean = first.normalized().equals(second.normalized(), ignoreCase = true)

private fun String.normalized(): String = Normalizer.normalize(this, Normalizer.Form.NFC)
