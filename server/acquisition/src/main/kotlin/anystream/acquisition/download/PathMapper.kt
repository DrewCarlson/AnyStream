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
package anystream.acquisition.download

import anystream.models.api.PathMapping
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.InvalidPathException
import java.nio.file.Path

private const val LONG_PATH = """\\?\"""
private const val LONG_SHARE = """\\?\UNC\"""

/**
 * Finds the files of a client in the file system of the server. The client can run on another system, or see its folders
 * at another place, like in a container.
 *
 * File names come from strangers, so nothing that could lead out of a folder is accepted.
 */
class PathMapper(
    mappings: List<PathMapping>,
    private val fileSystem: FileSystem = FileSystems.getDefault(),
) {
    private class Mapping(
        val client: ClientPath,
        val server: Path,
    )

    /** The longest first. */
    private val mappings = mappings
        .mapNotNull { mapping ->
            val client = ClientPath.parse(mapping.client) ?: return@mapNotNull null
            val server = serverPathOf(mapping.server) ?: return@mapNotNull null
            Mapping(client, server)
        }.sortedByDescending { it.client.names.size }

    /** Null when the server can't have it, or when it isn't a complete path. Whether it exists isn't checked. */
    fun toServer(clientPath: String): Path? {
        val path = ClientPath.parse(clientPath) ?: return null
        val mapping = mappings.firstOrNull { path.isIn(it.client) }
        if (mapping != null) return mapping.server.resolveNames(path.names.drop(mapping.client.names.size))
        return serverPathOf(clientPath)
    }

    /** A file of a download, as [ClientFile.path] has it. */
    fun toServer(
        clientFolder: String,
        path: String,
    ): Path? {
        val isWindows = ClientPath.parse(clientFolder)?.isWindows ?: return null
        if (isAbsoluteClientPath(path)) return null
        val names = splitClientPath(path, isWindows)?.ifEmpty { null } ?: return null
        return toServer(clientFolder)?.resolveNames(names)
    }

    private fun serverPathOf(text: String): Path? =
        try {
            fileSystem
                .getPath(text)
                .takeIf { path -> path.isAbsolute && path.none { it.toString() == ".." } }
                ?.normalize()
        } catch (_: InvalidPathException) {
            null
        }

    /** Names that are normal for the client can have a separator of the server's system. */
    private fun Path.resolveNames(names: List<String>): Path? =
        try {
            names
                .fold(this) { path, name -> path.resolve(name) }
                .takeIf { it.startsWith(this) && it.nameCount == nameCount + names.size && it == it.normalize() }
        } catch (_: InvalidPathException) {
            null
        }

    companion object {
        /** Whether both folders are complete paths, so that the mapping can be used. */
        fun isValid(
            mapping: PathMapping,
            fileSystem: FileSystem = FileSystems.getDefault(),
        ): Boolean = PathMapper(listOf(mapping), fileSystem).mappings.isNotEmpty()
    }
}

/** Without a "..", null when there is one. A backslash is a normal character everywhere but on Windows. */
private fun splitClientPath(
    path: String,
    isWindows: Boolean,
): List<String>? =
    (if (isWindows) path.split('/', '\\') else path.split('/'))
        .filter { it.isNotEmpty() && it != "." }
        .takeIf { names -> ".." !in names && names.none { '\u0000' in it } }

private class ClientPath(
    /** A drive like "c:", "//" for a share, or "/". */
    val root: String,
    val names: List<String>,
    val isWindows: Boolean,
) {
    fun isIn(folder: ClientPath): Boolean =
        root == folder.root &&
            names.size >= folder.names.size &&
            folder.names.zip(names).all { (name, other) -> name.equals(other, ignoreCase = isWindows) }

    companion object {
        fun parse(text: String): ClientPath? {
            val path = when {
                text.startsWith(LONG_SHARE, ignoreCase = true) -> """\\""" + text.drop(LONG_SHARE.length)
                text.startsWith(LONG_PATH) -> text.drop(LONG_PATH.length)
                else -> text
            }
            if (!isAbsoluteClientPath(path)) return null
            val (root, rest) = when {
                path.getOrNull(1) == ':' && path[0] != '/' -> path.take(2).lowercase() to path.drop(2)
                path.startsWith("""\\""") || path.startsWith("//") -> "//" to path.drop(2)
                else -> "/" to path
            }
            val isWindows = root != "/"
            return splitClientPath(rest, isWindows)?.let { ClientPath(root, it, isWindows) }
        }
    }
}
