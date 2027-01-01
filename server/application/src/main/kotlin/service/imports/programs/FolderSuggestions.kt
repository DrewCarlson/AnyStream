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

import anystream.models.api.ProgramFolder
import anystream.models.api.ProgramFolderSuggestion
import java.nio.file.FileSystem
import java.nio.file.Path

private const val CHECKED_FILES = 50
private const val MAX_SUGGESTIONS = 10

/** A video of the server or the other program. */
internal class KnownVideo(
    val path: String,
    val sizeBytes: Long,
)

/** A movie or show of the other program. */
internal class RemoteTitle(
    val id: Int,
    val path: String,
    /** 0 for movies. */
    val episodeCount: Int = 0,
)

/**
 * Finds out which folders of the server those of the other program are. Files are only compared with what the server knows, nothing
 * is looked up on the disks.
 */
internal class FolderSuggestions(
    private val libraries: TitleLibraries,
    private val fileSystem: FileSystem,
    /** Those with any of the sizes. */
    private val findVideos: suspend (sizes: Set<Long>) -> List<KnownVideo>,
) {
    /** @param findFiles some files of the titles in one folder. */
    suspend fun find(
        folders: List<String>,
        titles: List<RemoteTitle>,
        findFiles: suspend (List<RemoteTitle>) -> List<KnownVideo>,
    ): List<ProgramFolder> {
        val byFolder = titles.groupBy { title -> folders.findParent(title.path) ?: title.path.parentPath() }
        return (folders + byFolder.keys)
            .distinct()
            .filter { it.isNotEmpty() }
            .map { folder ->
                val inFolder = byFolder[folder].orEmpty()
                ProgramFolder(folder, inFolder.size, findSuggestions(folder, findFiles(inFolder)), inFolder.sumOf { it.episodeCount })
            }
    }

    private suspend fun findSuggestions(
        folder: String,
        remote: List<KnownVideo>,
    ): List<ProgramFolderSuggestion> {
        val files = remote
            .filter { it.path.isNotEmpty() }
            .spread(CHECKED_FILES)
            .mapNotNull { file -> findRelativeNames(folder, file.path)?.ifEmpty { null }?.let { it to file.sizeBytes } }
        val present = findVideos(files.mapTo(mutableSetOf()) { it.second })
            .mapNotNull { video -> fileSystem.getPathOrNull(video.path)?.let { it to video.sizeBytes } }
            .toSet()
        val candidates = files
            .flatMap { (names, size) -> present.mapNotNull { (path, found) -> if (found == size) path.withoutEnd(names) else null } }
            .toSet() + libraries.roots.map { it.path }

        return candidates
            .mapNotNull { candidate ->
                val library = libraries.find(candidate)?.let { libraries.libraries[it.libraryId] } ?: return@mapNotNull null
                ProgramFolderSuggestion(
                    serverPath = candidate.toString(),
                    libraryId = library.id,
                    libraryName = library.name,
                    foundCount = files.count { (names, size) -> candidate.resolveOrNull(names)?.let { it to size } in present },
                    checkedCount = files.size,
                )
            }.sortedWith(
                compareByDescending<ProgramFolderSuggestion> { it.foundCount }
                    .thenByDescending { it.serverPath == folder }
                    .thenByDescending { splitPath(it.serverPath).lastOrNull().equals(splitPath(folder).lastOrNull(), ignoreCase = true) }
                    .thenBy { it.serverPath },
            ).take(MAX_SUGGESTIONS)
    }
}

/** At most [count] of them, not only the first ones, as a disk can only have some of them. */
internal fun <T> List<T>.spread(count: Int): List<T> =
    if (size <= count) this else List(count) { index -> this[(index.toLong() * size / count).toInt()] }

private fun List<String>.findParent(path: String): String? =
    filter { findRelativeNames(it, path) != null }.maxByOrNull { splitPath(it).size }

private fun String.parentPath(): String = trimEnd('/', '\\').let { it.take(maxOf(it.lastIndexOf('/'), it.lastIndexOf('\\'), 0)) }

private fun Path.withoutEnd(names: List<String>): Path? {
    if (nameCount <= names.size) return null
    if (names.indices.any { getName(nameCount - names.size + it).toString() != names[it] }) return null
    return names.fold(this) { path, _ -> path.parent }
}

private fun Path.resolveOrNull(names: List<String>): Path? =
    runCatching {
        names.fold(this) { path, name -> path.resolve(name) }
    }.getOrNull()

private fun FileSystem.getPathOrNull(path: String): Path? = runCatching { getPath(path) }.getOrNull()
