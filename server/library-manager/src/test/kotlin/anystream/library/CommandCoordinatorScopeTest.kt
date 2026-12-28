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
package anystream.library

import anystream.commands.CommandAcceptance
import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.jobs.DEFAULT_JOB_PRIORITY
import anystream.library.jobs.DaoJobScopeResolver
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.LOOKUP_JOB_PRIORITY
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.TargetKind
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.time.Duration

/**
 * End-to-end coverage of [CommandCoordinator] wired through the real
 * [DaoJobScopeResolver]. Earlier tests use a stub resolver so they don't
 * exercise the (library, directory) lookup that pins a job's scope. This
 * suite specifically guards the regression where adding the *first*
 * directory to a library failed with `TargetNotFound` because no root
 * directory existed yet at scope-resolution time.
 */
class CommandCoordinatorScopeTest :
    FunSpec({

        val testTimeout = Duration.parse("10s")

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val fs by bindFileSystem()

        fun coordinator() =
            CommandCoordinator(
                jobDao = SqliteJobDao(db),
                policyResolver = NoOpPolicyResolver(),
                scopeResolver = DaoJobScopeResolver(libraryDao, mediaLinkDao, metadataDao, WantedTitleDao(db)),
            )

        test("AddLibraryRoot on an empty library succeeds and pins the job to the new directory")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()

                val acceptance = coordinator().submit(LibraryCommand.AddLibraryRoot(library.id, rootPath))

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                // Scope resolution materialised the root directory.
                val directory = libraryDao.fetchDirectoryByPath(rootPath).shouldNotBeNull()
                directory.libraryId shouldBe library.id

                // The enqueued row carries that (library, directory) scope.
                val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                row.stage shouldBe Stage.DISCOVER
                row.targetKind shouldBe TargetKind.LIBRARY
                row.libraryId shouldBe library.id
                row.directoryId shouldBe directory.id
            }

        test("AddLibraryRoot on a path that already exists in the library reuses the directory row")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val existing = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)

                val acceptance = coordinator().submit(LibraryCommand.AddLibraryRoot(library.id, rootPath))

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                row.directoryId shouldBe existing.id
                // Sanity: no duplicate directory was inserted.
                libraryDao.fetchDirectoriesByLibrary(library.id).map { it.id } shouldBe listOf(existing.id)
            }

        test("AddLibraryRoot on a path owned by another library is rejected with TargetNotFound")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val movie = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val tv = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val sharedPath = fs.getPath("/shared").createDirectory().absolutePathString()
                libraryDao.insertDirectory(parentId = null, libraryId = movie.id, path = sharedPath)

                val acceptance = coordinator().submit(LibraryCommand.AddLibraryRoot(tv.id, sharedPath))

                acceptance.shouldBeInstanceOf<CommandAcceptance.Rejected>()
                acceptance.reason shouldBe anystream.commands.RejectionReason.TargetNotFound
            }

        test("Library-wide identification on an empty library is rejected with TargetNotFound")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }

                val acceptance = coordinator().submit(
                    LibraryCommand.IdentifyTarget(anystream.models.LibraryTarget.Library(library.id, null)),
                )

                acceptance.shouldBeInstanceOf<CommandAcceptance.Rejected>()
                acceptance.reason shouldBe anystream.commands.RejectionReason.TargetNotFound
            }

        test("Library-wide identification against a library with at least one root succeeds")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val seeded = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)

                val acceptance = coordinator().submit(
                    LibraryCommand.IdentifyTarget(anystream.models.LibraryTarget.Library(library.id, null)),
                )

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                row.directoryId shouldBe seeded.id
            }

        test("scheduled lookups of albums and artists are accepted, and come after everything else")
            .config(timeout = testTimeout) {
                val album = TestLibrary(db).addAlbum("album", artist = "artist")
                val directory = mediaLinkDao
                    .findByRootMetadataIds(listOf(album), ContentAccess.All)
                    .single()
                    .directoryId
                for (id in listOf(album, MetadataId("artist"))) {
                    val command = LibraryCommand.RefreshMetadata(MetadataTarget.Book(id), RefreshDepth.SELF_ONLY)
                    val acceptance = coordinator().submit(command).shouldBeInstanceOf<CommandAcceptance.Accepted>()
                    val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                    row.directoryId shouldBe directory
                    row.priority shouldBe LOOKUP_JOB_PRIORITY
                }
                val command = LibraryCommand.RefreshMetadata(MetadataTarget.Book(album), RefreshDepth.SELF_ONLY)
                val manual = coordinator()
                    .submit(command, trigger = JobTrigger.MANUAL)
                    .shouldBeInstanceOf<CommandAcceptance.Accepted>()
                SqliteJobDao(db).get(manual.jobId).shouldNotBeNull().priority shouldBe DEFAULT_JOB_PRIORITY
            }
    })
