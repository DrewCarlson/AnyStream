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
package anystream.service.rename

import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.text.Normalizer
import kotlin.io.path.name

internal class RenameProblem(
    message: String,
) : IllegalArgumentException(message)

internal fun ensureRename(
    condition: Boolean,
    reason: String,
) {
    if (!condition) throw RenameProblem(reason)
}

internal const val CHANGED = "The files have changed. Find changes again."
internal const val OCCUPIED = "Another file or folder already has this name."
internal const val UNSUPPORTED = "This server can preview names but can’t safely rename files on this system."
internal const val BUSY = "The library is in use. Try again after playback, scans and downloads finish."

internal fun safeName(name: String): Boolean =
    name.isNotBlank() && name == name.trim() && !name.startsWith('.') && !name.endsWith('.') &&
        name.none { it.isISOControl() || it in """/\:*?"<>|""" } && name.toByteArray().size <= 255 &&
        !Regex("""(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])""").matches(name.substringBefore('.'))

internal fun Path.comparisonKey(): String = Normalizer.normalize(toString(), Normalizer.Form.NFC).lowercase()

internal fun Path.identity(): String {
    val attributes = Files.readAttributes(this, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    val key = attributes.fileKey() ?: throw RenameProblem(UNSUPPORTED)
    if (attributes.isDirectory) return "d:$key"
    ensureRename(attributes.isRegularFile, "Links and special files can’t be renamed.")
    return "f:$key:${attributes.size()}:${attributes.lastModifiedTime()}"
}

internal fun Path.checkParent(root: Path) {
    ensureRename(isAbsolute && startsWith(root) && this != root && normalize() == this, CHANGED)
    ensureRename(parent.toRealPath() == parent && Files.isWritable(parent), "Check folder permissions and symbolic links.")
}

internal fun Path.existsExactly(): Boolean =
    Files.exists(this, NOFOLLOW_LINKS) &&
        Files.newDirectoryStream(parent).use { entries -> entries.any { it.name == name } }

/** No check-then-replace fallback. Both calls reject a target that appears during the rename. */
fun interface ExclusiveMove {
    val supported: Boolean get() = true

    fun rename(
        root: Path,
        from: Path,
        to: Path,
        identity: String,
    )
}

internal object RenameDisk : ExclusiveMove {
    private val mac = Platform.isMac()
    private val libc by lazy { NativeLibrary.getInstance(Platform.C_LIBRARY_NAME) }
    private val move by lazy {
        try {
            if (mac || Platform.isLinux()) libc.getFunction(if (mac) "renameatx_np" else "renameat2") else null
        } catch (_: LinkageError) {
            null
        }
    }

    override val supported: Boolean get() = move != null

    private inline fun <T> directory(
        path: Path,
        action: (Int) -> T,
    ): T {
        // O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC
        val flags = if (mac) 0x1100100 else 0xb0000
        val fd = libc.getFunction("open").invokeInt(arrayOf<Any>(path.toString(), flags))
        if (fd < 0) throw IOException("Couldn't open the parent folder.")
        try {
            return action(fd)
        } finally {
            libc.getFunction("close").invokeInt(arrayOf<Any>(fd))
        }
    }

    override fun rename(
        root: Path,
        from: Path,
        to: Path,
        identity: String,
    ) {
        val operation = move ?: throw RenameProblem(UNSUPPORTED)
        ensureRename(root.fileSystem == FileSystems.getDefault(), UNSUPPORTED)
        from.checkParent(root)
        to.checkParent(root)
        ensureRename(from.identity() == identity, CHANGED)
        if (!Files.notExists(to, NOFOLLOW_LINKS)) throw FileAlreadyExistsException(to.toString())
        directory(from.parent) { source ->
            directory(to.parent) { target ->
                ensureRename(from.identity() == identity, CHANGED)
                val result = operation.invokeInt(arrayOf<Any>(source, from.name, target, to.name, if (mac) 4 else 1))
                if (result != 0) throw IOException("The disk refused a move without replacement.")
            }
        }
        ensureRename(to.identity() == identity, CHANGED)
    }
}
