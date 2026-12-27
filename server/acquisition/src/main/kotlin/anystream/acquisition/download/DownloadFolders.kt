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

import anystream.db.LibraryDao
import anystream.db.tables.references.LIBRARY_IMPORT
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.Directory
import anystream.models.FileTransfer
import anystream.models.Library
import anystream.models.LibraryImport
import anystream.models.MediaKind
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.LibraryFolderCheck
import anystream.util.CheckRunner
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.plus
import org.jooq.DSLContext
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isReadable
import kotlin.time.Duration.Companion.seconds

private val TIMEOUT = 10.seconds
private val IMPORTED_KINDS = setOf(MediaKind.MOVIE, MediaKind.TV)

class DownloadFolderCheck(
    /** Null when the server can't find it. */
    val serverFolder: String?,
    val warnings: List<DownloadClientWarning>,
    val libraryFolders: List<LibraryFolderCheck> = emptyList(),
)

/** Finds out how files get from the folder of a client into the libraries. */
@SingleIn(ServerScope::class)
@Inject
class DownloadFolders(
    private val db: DSLContext,
    private val libraryDao: LibraryDao,
    private val fs: FileSystem,
    scope: CoroutineScope,
) {
    internal var links = LinkTest()
    private val runner = CheckRunner(scope + Dispatchers.IO, TIMEOUT)

    /**
     * @param folder in the file system of the client.
     * @param keepsFiles whether the client still needs its files, see [DownloadClientAbilities.seeds].
     * @param onlyImports to leave out libraries that don't get any downloads.
     */
    suspend fun check(
        folder: String?,
        paths: PathMapper,
        keepsFiles: Boolean,
        onlyImports: Boolean = false,
    ): DownloadFolderCheck {
        val directories = libraryDao.fetchRootsAndMounts()
        val importing = if (onlyImports) {
            db
                .selectFrom(LIBRARY_IMPORT)
                .awaitInto<LibraryImport>()
                .map { it.libraryId }
                .toSet()
        } else {
            null
        }
        val targets = libraryDao
            .fetchLibraries()
            .filter { it.mediaKind in IMPORTED_KINDS && (importing == null || it.id in importing) }
            .map(Library::id)
            .toSet()
        val path = folder?.let(paths::toServer)
        // Network drives that are gone can block for minutes.
        val result = runner.run("$folder $path $keepsFiles $onlyImports") {
            inspect(folder, path, directories, directories.filter { it.libraryId in targets }, keepsFiles)
        }
        return result?.getOrNull() ?: DownloadFolderCheck(
            serverFolder = null,
            warnings = listOf(DownloadClientWarning(DownloadClientWarningKind.FOLDER_NOT_READABLE, path = folder)),
        )
    }

    private suspend fun inspect(
        clientFolder: String?,
        path: Path?,
        directories: List<Directory>,
        targets: List<Directory>,
        keepsFiles: Boolean,
    ): DownloadFolderCheck {
        // Clients create the folder of a category with its first download, so the one above it is enough.
        val folder = listOfNotNull(path, path?.parent?.takeIf { it != it.root }).firstOrNull { it.isDirectory() }
        val warnings = buildList {
            when {
                folder == null -> add(DownloadClientWarning(DownloadClientWarningKind.FOLDER_NOT_FOUND, path = clientFolder))
                !folder.isReadable() -> add(DownloadClientWarning(DownloadClientWarningKind.FOLDER_NOT_READABLE, path = clientFolder))
            }
            if (path != null && folder != null) {
                val downloads = if (folder == path) path.resolved() else folder.resolved().resolve(path.fileName)
                directories
                    .filter { it.parentId == null && downloads.overlaps(fs.getPath(it.filePath)) }
                    .forEach { add(DownloadClientWarning(DownloadClientWarningKind.FOLDER_IN_LIBRARY, path = it.filePath)) }
            }
        }
        // Without the folder nothing can be tested.
        val results = folder?.let { links.testFolders(it, targets.map { target -> fs.getPath(target.filePath) }, keepsFiles) }
        val checks = targets.mapIndexed { index, target ->
            val result = results?.get(index)
            LibraryFolderCheck(target.libraryId, target.id, target.filePath, result?.transfer, result?.problem)
        }
        val copied = checks.filter { it.transfer == FileTransfer.COPY }
        return DownloadFolderCheck(
            serverFolder = path?.takeIf { folder != null }?.toString(),
            warnings = warnings + copied.map { DownloadClientWarning(DownloadClientWarningKind.CANNOT_LINK, it.path, it.problem) },
            libraryFolders = checks,
        )
    }
}

/** Unfinished downloads would become titles, and every hard link a second version. */
private fun Path.overlaps(library: Path): Boolean {
    val other = library.resolved()
    return startsWith(other) || other.startsWith(this)
}

private fun Path.resolved(): Path =
    try {
        toRealPath()
    } catch (_: IOException) {
        toAbsolutePath().normalize()
    }
