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

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/**
 * Moves a file on its disk. Fails with a [FileAlreadyExistsException] when there is one at [target], also when that has just
 * appeared, which moving can't guarantee by itself. On disks without hard links, one that appears right between the check and
 * the move is still replaced, as there is no other way to move it there.
 */
fun moveWithoutReplacing(
    source: Path,
    target: Path,
) {
    val isLinked = Files.isRegularFile(source, NOFOLLOW_LINKS) && link(source, target)
    if (!isLinked) {
        // Folders, and disks without hard links.
        if (Files.exists(target, NOFOLLOW_LINKS)) throw FileAlreadyExistsException(target.toString())
        Files.move(source, target, ATOMIC_MOVE)
        return
    }
    try {
        Files.delete(source)
    } catch (_: NoSuchFileException) {
    } catch (e: IOException) {
        Files.delete(target)
        throw e
    }
}

/** @return false when the disk can't do it. */
private fun link(
    source: Path,
    target: Path,
): Boolean =
    try {
        Files.createLink(target, source)
        true
    } catch (e: FileAlreadyExistsException) {
        // The server was stopped before it deleted the old name.
        if (!haveSeparateNames(source, target)) throw e
        true
    } catch (_: IOException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    }

/**
 * Whether both are names of the same file, so that it's still there without one of them. Disks can take two spellings for one
 * name, like those with other cases or accents, which only the list of the folder tells apart.
 */
private fun haveSeparateNames(
    source: Path,
    target: Path,
): Boolean {
    if (!Files.isSameFile(source, target)) return false
    return listOf(source, target).all { path ->
        Files.newDirectoryStream(path.toAbsolutePath().parent).use { entries ->
            entries.any { it.fileName.toString() == path.fileName.toString() }
        }
    } && !(source.fileName.toString() == target.fileName.toString() && haveSameFolder(source, target))
}

private fun haveSameFolder(
    source: Path,
    target: Path,
): Boolean = Files.isSameFile(source.toAbsolutePath().parent, target.toAbsolutePath().parent)
