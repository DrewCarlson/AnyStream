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

import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.acquisition.download.DownloadClientFactory
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.DownloadFolders
import anystream.db.DownloadClientDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.models.api.FileNamePreviewBody
import anystream.models.api.LibraryImportSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

private object NoSecrets : SecretStore {
    override fun encrypt(text: String): String = text

    override fun decrypt(text: String): String = text
}

class LibraryImportsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val requests = mutableListOf<AcquisitionId>()
        beforeTest { requests.clear() }

        val importer = object : Importer {
            override suspend fun start() = Unit

            override fun request(
                id: AcquisitionId,
                replacedFiles: List<FileInPlace>,
            ) {
                requests += id
            }

            override fun resume(id: AcquisitionId) = Unit

            override suspend fun cancel(id: AcquisitionId) = Unit
        }

        fun ImportFixture.createImports(): LibraryImports {
            val scope = CoroutineScope(Dispatchers.IO)
            val clientDao = DownloadClientDao(db)
            val folders = DownloadFolders(libraries, imports, fs, scope)
            val factory = DownloadClientFactory { _, _ -> error("There is no client") }
            val clients = DownloadClients(clientDao, NoSecrets, KnownSecrets { }, factory, folders, fs)
            return LibraryImports(imports, libraries, clientDao, dao, clients, states, importer, scope, clock)
        }

        val patterns = FileNamePatterns("{Movie Title} ({Release Year})", "{Movie Title} ({Release Year})")

        test("downloads that waited for the names of files go on") {
            with(ImportFixture(db, fs).prepare()) {
                imports.delete(movies.libraryId)
                val id = addMovieDownload()
                run(id)
                row(id).reason shouldBe AcquisitionReason.IMPORT_NOT_SET_UP
                val service = createImports()
                service
                    .findAll()
                    .libraries
                    .single { it.mediaKind == MediaKind.MOVIE }
                    .settings
                    .shouldBeNull()

                val saved = service.save(movies.libraryId, LibraryImportSettings(patterns, movies.id))
                saved.shouldBeInstanceOf<SaveImportResult.Saved>().library.run {
                    settings.shouldNotBeNull().directoryId shouldBe movies.id
                    folders.map { it.path } shouldContainExactly listOf("/movies")
                }
                requests shouldContainExactly listOf(id)
                row(id).state shouldBe AcquisitionState.IMPORTING
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
            }
        }

        test("the preview shows simple titles that everybody knows, whatever the library has") {
            with(ImportFixture(db, fs).prepare()) {
                addPresent(MOVIE_PATH, ids("movie"))
                val pattern =
                    "{Movie Title} ({Release Year}) {edition-{Edition Tags}} {Quality Full} {MediaInfo VideoCodec} {Original Title}"
                val service = createImports()
                val names = FileNamePatterns("{Movie Title} ({Release Year})", pattern)
                val movie = service.preview(FileNamePreviewBody(movies.libraryId, MediaKind.MOVIE, names))
                val paths = movie.examples.filter { it.field == FileNamePatternField.FILE }.map { it.path }
                paths shouldHaveSize 2
                paths[0] shouldBe "Alien (1979)/Alien (1979) Bluray-1080p x265 Alien.1979.1080p.BluRay.x265-GROUP.mkv"
                paths[1] shouldContain "{edition-Director's Cut}"

                addPresent(EPISODE_PATH, ids("e1"))
                val episodes = FileNamePatterns("{Series Title}", "{Series Title} S{season:00}E{episode:00} {Release Group}")
                val show = service.preview(FileNamePreviewBody(shows.libraryId, MediaKind.TV, episodes))
                val files = show.examples.filter { it.field == FileNamePatternField.FILE }.map { it.path }
                files shouldContainExactly
                    listOf("Twin Peaks/Season 01/Twin Peaks S01E01 GROUP.mkv", "Twin Peaks/Season 01/Twin Peaks S01E01-E02 GROUP.mkv")
            }
        }

        test("nothing is saved that can't work") {
            with(ImportFixture(db, fs).prepare()) {
                val service = createImports()
                val before = imports.find(movies.libraryId)
                service.save(LibraryId("missing"), LibraryImportSettings(patterns)) shouldBe SaveImportResult.NotFound
                service.save(movies.libraryId, LibraryImportSettings(patterns, shows.id)) shouldBe SaveImportResult.FolderNotFound
                service
                    .save(movies.libraryId, LibraryImportSettings(FileNamePatterns("Movies", "{Movie Title}")))
                    .shouldBeInstanceOf<SaveImportResult.Invalid>()
                    .preview.issues
                    .shouldNotBeEmpty()
                imports.find(movies.libraryId) shouldBe before
                service.delete(movies.libraryId) shouldBe true
                service.delete(movies.libraryId) shouldBe false
            }
        }
    })
