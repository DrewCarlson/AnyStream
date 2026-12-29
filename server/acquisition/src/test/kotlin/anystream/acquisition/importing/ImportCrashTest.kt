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

import anystream.db.createTestDatabase
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.FileTransfer
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.io.path.exists
import kotlin.io.path.fileSize

private const val OTHER_PATH = "/movies/Quiet River (2024)/movie.avi"

/** Whatever the server does when it's stopped, it ends the same way after the next start. */
class ImportCrashTest :
    FunSpec({
        /** Stops the server at one point after the other, each time with a new database, until an import runs through. */
        suspend fun checkEveryPoint(
            start: suspend ImportFixture.() -> AcquisitionId,
            whileStopped: suspend ImportFixture.() -> Unit = {},
            check: suspend ImportFixture.(AcquisitionId) -> Unit,
        ) {
            var point = 0
            var isCrashed = true
            while (isCrashed) {
                val (connection, db) = createTestDatabase()
                connection.use {
                    Jimfs.newFileSystem(Configuration.unix()).use { fs ->
                        withClue("Stopped at point $point") {
                            with(ImportFixture(db, fs).prepare()) {
                                val id = start()
                                crashes.crashAt(point)
                                isCrashed = try {
                                    run(id)
                                    false
                                } catch (_: Crash) {
                                    true
                                }
                                if (isCrashed) {
                                    whileStopped()
                                    recover(id) shouldBe ImportProgress.FINISHED
                                }
                                row(id).importedAt.shouldNotBeNull()
                                dao.findFiles(id).all { it.step in PRESENT_STEPS } shouldBe true
                                recycled.findUnfinished().shouldBeEmpty()
                                val imported = dao.findEvents(ContentAccess.All, 50, acquisitionId = id).events
                                imported.filter { it.kind == AcquisitionEventKind.IMPORTED } shouldHaveSize 1
                                check(id)
                            }
                        }
                    }
                }
                point++
            }
            // Otherwise it hasn't been stopped where it matters.
            point shouldBeGreaterThan 4
        }

        suspend fun ImportFixture.checkReplaced(id: AcquisitionId) {
            filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
            markOf(MOVIE_PATH) shouldBe "new"
            val old = recycledFiles().single()
            markOf(old.path) shouldBe "old"
            val events = dao.findEvents(ContentAccess.All, 50, acquisitionId = id).events
            events.single { it.kind == AcquisitionEventKind.REPLACED }.recycledId shouldBe old.id
        }

        test("links") {
            checkEveryPoint({ addMovieDownload() }) { id ->
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                isSameFile(fs.getPath(MOVIE_PATH), fs.getPath(downloaded(id).single())) shouldBe true
                row(id).state shouldBe AcquisitionState.SEEDING
            }
        }

        test("copies that can't be checked after a crash aren't broken") {
            val reasons = (0..30).map { point ->
                val (connection, db) = createTestDatabase()
                connection.use {
                    Jimfs.newFileSystem(Configuration.unix()).use { fs ->
                        with(ImportFixture(db, fs).prepare()) {
                            operations.canLink = false
                            val id = addMovieDownload { it.copy(isPrivate = false) }
                            crashes.crashAt(point)
                            try {
                                run(id)
                            } catch (_: Crash) {
                            }
                            library.canMeasure = false
                            recover(id)
                            row(id).run {
                                state shouldNotBe AcquisitionState.FAILED
                                clientRemoval.shouldBeNull()
                                downloaded(id) shouldHaveSize 1
                                reason
                            }
                        }
                    }
                }
            }
            reasons.toSet() shouldBe setOf(null, AcquisitionReason.NOT_CHECKED)
        }

        test("copies") {
            checkEveryPoint(
                start = {
                    operations.canLink = false
                    addMovieDownload()
                },
            ) { id ->
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                markOf(MOVIE_PATH) shouldBe "new"
                downloaded(id) shouldHaveSize 1
            }
        }

        for (canLink in listOf(true, false)) {
            test("moves ${if (canLink) "on one disk" else "to another disk"}") {
                checkEveryPoint(
                    start = {
                        operations.canLink = canLink
                        contents.isRemoved = true
                        addMovieDownload { it.fromUsenet() }
                    },
                    // There is always at least one complete file.
                    whileStopped = {
                        val files = filesIn("/movies") + filesIn("/downloads")
                        files.map { fs.getPath(it).fileSize() } shouldContain 1_500_000L
                    },
                ) { id ->
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                    markOf(MOVIE_PATH) shouldBe "new"
                    downloaded(id).shouldBeEmpty()
                    file(id).transfer shouldBe FileTransfer.MOVE
                    row(id).state shouldBe AcquisitionState.FINISHED
                }
            }
        }

        for (canLink in listOf(true, false)) {
            test("a new file at the path of the old one, ${if (canLink) "linked" else "copied"}") {
                checkEveryPoint(
                    start = {
                        operations.canLink = canLink
                        addReplaceable(MOVIE_PATH, ids("movie"))
                        addMovieDownload()
                    },
                    whileStopped = { marksIn("/movies") shouldContain "old" },
                ) { id -> checkReplaced(id) }
            }
        }

        test("a moved file at the path of the old one") {
            checkEveryPoint(
                start = {
                    contents.isRemoved = true
                    addReplaceable(MOVIE_PATH, ids("movie"))
                    addMovieDownload { it.fromUsenet() }
                },
                whileStopped = { marksIn("/movies") shouldContain "old" },
            ) { id ->
                checkReplaced(id)
                downloaded(id).shouldBeEmpty()
            }
        }

        test("a new file next to the old one") {
            checkEveryPoint(
                start = {
                    addReplaceable(OTHER_PATH, ids("movie"))
                    addMovieDownload()
                },
                whileStopped = { marksIn("/movies") shouldContain "old" },
            ) { id ->
                checkReplaced(id)
                links.all() shouldHaveSize 1
            }
        }

        test("a season that replaces a file with two episodes") {
            val old = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01-E02 - Both.mkv"
            checkEveryPoint(
                start = {
                    addReplaceable(old, ids("e1", "e2"))
                    addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                },
                whileStopped = { marksIn("/tv") shouldContain "old" },
            ) {
                marksIn("/tv/Dark Harbor") shouldContainExactly listOf("new S01E01", "new S01E02")
                recycledFiles().single().originalPath shouldBe old
            }
        }

        test("the client can be gone once the old file is in the recycle bin") {
            checkEveryPoint(
                start = {
                    addReplaceable(MOVIE_PATH, ids("movie"))
                    addMovieDownload()
                },
                whileStopped = { contents.isGone = !fs.getPath(MOVIE_PATH).exists() },
            ) { id -> checkReplaced(id) }
        }
    })
