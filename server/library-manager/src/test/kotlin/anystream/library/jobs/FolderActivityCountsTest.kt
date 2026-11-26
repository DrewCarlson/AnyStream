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
package anystream.library.jobs

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Clock
import kotlin.time.Duration

/**
 * Verifies the media-link counts now surfaced on
 * [FolderActivitySnapshot]: total / unmatched / broken / lastScanCompletedAt.
 *
 * The job-rollup parts (perStageProgress, dominantStage, active) are
 * exercised elsewhere; this suite focuses on the new fields and on the
 * "no jobs ever, but the folder exists" case where the snapshot now
 * surfaces counts of 0 instead of returning null.
 */
class FolderActivityCountsTest :
    FunSpec({
        val testTimeout = Duration.parse("10s")

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val fs by bindFileSystem()

        fun dao() = SqliteJobDao(db)

        test("folderActivity surfaces media-link rollup counts under the folder")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val directory = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)

                // One healthy READY item.
                val healthyPath = fs.getPath("/movies/healthy.mkv").createFile()
                val healthy = healthyPath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                mediaLinkDao.insertLink(healthy).shouldBeTrue()
                mediaLinkDao.setLifecycleState(healthy.id, LifecycleState.READY)

                // One FAILED item (broken).
                val brokenPath = fs.getPath("/movies/broken.mkv").createFile()
                val broken = brokenPath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                mediaLinkDao.insertLink(broken).shouldBeTrue()
                mediaLinkDao.setLifecycleState(broken.id, LifecycleState.FAILED)

                // One SCANNED-without-metadata item (unmatched).
                val unmatchedPath = fs.getPath("/movies/unmatched.mkv").createFile()
                val unmatched = unmatchedPath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                mediaLinkDao.insertLink(unmatched).shouldBeTrue()
                mediaLinkDao.setLifecycleState(unmatched.id, LifecycleState.SCANNED)

                // One MATCHED item (in flight, doesn't count as broken/unmatched).
                val flightPath = fs.getPath("/movies/inflight.mkv").createFile()
                val flight = flightPath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                mediaLinkDao.insertLink(flight).shouldBeTrue()
                mediaLinkDao.setLifecycleState(flight.id, LifecycleState.MATCHED)

                val snapshot = dao().folderActivity(library.id, directory.id).shouldNotBeNull()
                snapshot.itemsCount shouldBe 4
                snapshot.brokenCount shouldBe 1
                snapshot.unmatchedCount shouldBe 1
                snapshot.totalJobs shouldBe 0
                snapshot.lastScanCompletedAt.shouldBeNull()
            }

        test("folderActivity returns a snapshot for an empty folder with no jobs")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val directory = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)

                val snapshot = dao().folderActivity(library.id, directory.id).shouldNotBeNull()
                snapshot.itemsCount shouldBe 0
                snapshot.totalJobs shouldBe 0
                snapshot.active shouldBe false
            }

        test("folderActivity returns null for an unknown directory")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val unknownDir = anystream.models.DirectoryId("does-not-exist")

                dao().folderActivity(library.id, unknownDir).shouldBeNull()
            }
    })
