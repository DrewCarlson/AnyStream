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
package anystream.service.imports.programs

import anystream.acquisition.download.PathMapper
import anystream.db.LibraryDao
import anystream.models.DirectoryId
import anystream.models.ImportFolder
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.PathMapping
import java.nio.file.FileSystem
import java.nio.file.Path

private const val NOWHERE = ".anystream-not-chosen"

/** Where the server has the folder of a movie or show. */
internal class TitlePlace(
    val libraryId: LibraryId,
    val directoryId: DirectoryId,
    /** Below the directory, null for the directory itself. */
    val folder: String?,
)

/** The libraries of movies or shows, and their folders. */
internal class TitleLibraries(
    val libraries: Map<LibraryId, Library>,
    /** All folders of libraries, and disks below them. */
    private val folders: List<Folder>,
) {
    class Folder(
        val id: DirectoryId,
        val libraryId: LibraryId,
        val path: Path,
        val isRoot: Boolean,
    )

    /** Without those that are below another one. */
    val roots: List<Folder> get() = folders.filter { it.isRoot }

    fun find(path: Path): Folder? = folders.filter { path.startsWith(it.path) }.maxByOrNull { it.path.nameCount }

    companion object {
        suspend fun load(
            dao: LibraryDao,
            fileSystem: FileSystem,
            kind: MediaKind,
        ): TitleLibraries {
            val libraries = dao.fetchLibraries().filter { it.mediaKind == kind }.associateBy { it.id }
            val folders = dao
                .fetchRootsAndMounts()
                .filter { it.libraryId in libraries }
                .map { Folder(it.id, it.libraryId, fileSystem.getPath(it.filePath), isRoot = it.parentId == null) }
            return TitleLibraries(libraries, folders)
        }
    }
}

/** Translates paths of the other program with the [folders] that a person has chosen. */
internal class TitleFolders(
    folders: List<ImportFolder>,
    private val libraries: TitleLibraries,
    fileSystem: FileSystem,
) {
    // Without a choice, the path of the other program would count as one of the server.
    private val nowhere = fileSystem.rootDirectories
        .first()
        .resolve(NOWHERE)
        .toString()
    private val mapper = PathMapper(folders.map { PathMapping(it.path, it.serverPath ?: nowhere) }, fileSystem)

    fun toServer(path: String): Path? = mapper.toServer(path)

    /** Null when it isn't in one of the libraries. */
    fun findPlace(path: String): TitlePlace? {
        val folder = toServer(path) ?: return null
        val parent = libraries.find(folder) ?: return null
        val name = parent.path
            .relativize(folder)
            .joinToString("/")
            .ifEmpty { null }
        return TitlePlace(parent.libraryId, parent.id, name)
    }
}

/** The parts of a path of any system, without its drive. Backslashes only separate them on Windows. */
internal fun splitPath(path: String): List<String> {
    val isWindows = path.getOrNull(1) == ':' || path.startsWith("""\\""")
    val names = if (isWindows) path.drop(2).split('/', '\\') else path.split('/')
    return names.filter { it.isNotEmpty() }
}

/** Null when the [path] isn't below the [folder]. */
internal fun findRelativeNames(
    folder: String,
    path: String,
): List<String>? {
    val start = splitPath(folder)
    val names = splitPath(path)
    val isSameRoot = path.take(2).equals(folder.take(2), ignoreCase = true) || folder.length < 2
    return names.drop(start.size).takeIf { isSameRoot && names.take(start.size) == start }
}
