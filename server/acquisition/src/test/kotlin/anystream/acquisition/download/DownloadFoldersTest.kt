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
import anystream.db.LibraryImportDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.FileTransfer
import anystream.models.MediaKind
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.PathMapping
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Feature
import com.google.common.jimfs.Jimfs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.nio.file.FileSystem
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries

class DownloadFoldersTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val scope = CoroutineScope(Dispatchers.IO)

        fun folders(fileSystem: FileSystem) = DownloadFolders(LibraryDao(db), LibraryImportDao(db), fileSystem, scope)

        fun samePaths(fileSystem: FileSystem) = PathMapper(emptyList(), fileSystem)

        suspend fun addLibrary(
            kind: MediaKind,
            path: String,
            fileSystem: FileSystem = fs,
        ) {
            fileSystem.getPath(path).createDirectories()
            val dao = LibraryDao(db)
            dao.insertDirectory(null, dao.insertLibrary(kind, path).id, path)
        }

        test("files are linked for torrents and moved for Usenet, and nothing is left of the test") {
            val downloads = fs.getPath("/data/downloads").createDirectories()
            addLibrary(MediaKind.MOVIE, "/data/media/Movies")
            addLibrary(MediaKind.MUSIC, "/data/media/Music")
            val mapped = PathMapper(listOf(PathMapping("/client", "/data/downloads")), fs)

            val result = folders(fs).check("/client", mapped, keepsFiles = true)
            result.serverFolder shouldBe "/data/downloads"
            result.warnings.shouldBeEmpty()
            result.libraryFolders.single().run {
                path shouldBe "/data/media/Movies"
                transfer shouldBe FileTransfer.LINK
                problem.shouldBeNull()
            }
            val usenet = folders(fs).check("/client", mapped, keepsFiles = false)
            usenet.libraryFolders.single().transfer shouldBe FileTransfer.MOVE

            downloads.listDirectoryEntries().shouldBeEmpty()
            fs.getPath("/data/media/Movies").listDirectoryEntries().shouldBeEmpty()
        }

        test("a disk without links needs copies, which is only a problem for torrents") {
            Jimfs
                .newFileSystem(
                    Configuration
                        .unix()
                        .toBuilder()
                        .setSupportedFeatures(Feature.SYMBOLIC_LINKS)
                        .build(),
                ).use { other ->
                    other.getPath("/downloads").createDirectories()
                    addLibrary(MediaKind.TV, "/shows", other)
                    val torrents = folders(other).check("/downloads", samePaths(other), keepsFiles = true)
                    torrents.libraryFolders.single().transfer shouldBe FileTransfer.COPY
                    torrents.warnings.map { it.kind to it.path } shouldContainExactly
                        listOf(DownloadClientWarningKind.CANNOT_LINK to "/shows")
                    val usenet = folders(other).check("/downloads", samePaths(other), keepsFiles = false)
                    usenet.libraryFolders.single().transfer shouldBe FileTransfer.MOVE
                    usenet.warnings.shouldBeEmpty()
                }
        }

        test("a download folder in a library is noticed in both directions and through links") {
            addLibrary(MediaKind.MOVIE, "/media/Movies")
            fs.getPath("/media/Movies/downloads").createDirectories()
            Files.createSymbolicLink(fs.getPath("/link"), fs.getPath("/media/Movies/downloads"))
            fs.getPath("/media/Movies2").createDirectories()

            suspend fun warnings(folder: String) =
                folders(fs).check(folder, samePaths(fs), keepsFiles = true).warnings.map { it.kind to it.path }
            val expected = listOf(DownloadClientWarningKind.FOLDER_IN_LIBRARY to "/media/Movies")
            warnings("/media/Movies/downloads") shouldBe expected
            warnings("/link") shouldBe expected
            warnings("/media") shouldBe expected
            warnings("/media/Movies2").shouldBeEmpty()
            // Not there yet.
            warnings("/link/new") shouldBe expected
        }

        test("a folder that the server can't find is told with the path of the client") {
            addLibrary(MediaKind.MOVIE, "/movies")
            listOf("/missing", "relative", "/movies/../etc", null).forEach { folder ->
                val result = folders(fs).check(folder, samePaths(fs), keepsFiles = true)
                result.serverFolder.shouldBeNull()
                result.warnings.single().run {
                    kind shouldBe DownloadClientWarningKind.FOLDER_NOT_FOUND
                    path shouldBe folder
                }
                // Nothing is known about links then.
                result.libraryFolders.single().run {
                    transfer.shouldBeNull()
                    problem.shouldBeNull()
                }
            }
        }

        test("only libraries that get downloads are tested for the health of the server") {
            fs.getPath("/downloads").createDirectories()
            addLibrary(MediaKind.MOVIE, "/movies")
            val dao = LibraryDao(db)

            suspend fun tested() =
                folders(fs).check("/downloads", samePaths(fs), keepsFiles = true, onlyImports = true).libraryFolders.map { it.path }
            tested().shouldBeEmpty()
            db.execute(
                "INSERT INTO library_import (library_id, title_folder_pattern, file_pattern, colon_style, episode_style) " +
                    "VALUES (?, 'a', 'b', 'SMART', 'RANGE')",
                dao
                    .fetchLibraries()
                    .single()
                    .id.value,
            )
            tested() shouldBe listOf("/movies")
        }
    })
