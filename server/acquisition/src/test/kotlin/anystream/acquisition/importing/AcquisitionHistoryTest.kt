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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.tracking.Requester
import anystream.db.MediaLinkVersion
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.library.files.RecycleRequest
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.ContentAccess
import anystream.models.ImportStep
import anystream.models.LifecycleState
import anystream.models.RecycledFileId
import anystream.models.api.AcquisitionProblem
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.moveTo
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class AcquisitionHistoryTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val everybody = Requester(userId = null, access = ContentAccess.All)

        /** The movie was replaced at the same path. */
        suspend fun createReplaced(oldPath: String = MOVIE_PATH): Pair<ImportFixture, AcquisitionId> {
            val fixture = ImportFixture(db, fs).prepare()
            val version = fixture.addVersion("movie")
            fixture.addReplaceable(
                oldPath,
                ids("movie"),
                release = fixture.releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264-GROUP"),
            )
            val id = fixture.addMovieDownload { it.copy(versionId = version.id) }
            fixture.run(id)
            return fixture to id
        }

        suspend fun ImportFixture.refuse(id: RecycledFileId): AcquisitionProblem =
            shouldThrow<AcquisitionException> { history.restore(id, everybody) }.problem

        test("the history tells what was imported and replaced, with the quality of both") {
            val (fixture, id) = createReplaced()
            val events = fixture.history.findOf(id, ContentAccess.All)
            events.associate { it.kind to it.quality } shouldBe
                mapOf(
                    AcquisitionEventKind.STARTED to "1080p WEB-DL",
                    AcquisitionEventKind.IMPORTED to "1080p WEB-DL",
                    AcquisitionEventKind.REPLACED to "720p WEB-DL",
                )
            events.map { it.metadataId?.value }.toSet() shouldBe setOf("movie")
            // Later events don't have it.
            events.mapNotNull { event -> event.startedBy?.let { event.kind to it } } shouldBe
                listOf(AcquisitionEventKind.STARTED to fixture.dao.find(id)?.startedBy)
            fixture.history.findRecycled(ContentAccess.All).files.single().run {
                fileName shouldBe "Quiet River (2024).mkv"
                quality shouldBe "720p WEB-DL"
                deleteAt shouldBe movedAt + 7.days
                this.id shouldBe events.firstNotNullOf { it.recycledFileId }
            }
            fixture.history
                .find(ContentAccess(libraryIds = emptySet()))
                .events
                .shouldBeEmpty()
        }

        test("the old file gets its path back, and the new one can be restored as well") {
            val (fixture) = createReplaced()
            with(fixture) {
                val user = users.addUser("anna")
                history.restore(recycledFiles().single().id, Requester(user, ContentAccess.All))
                markOf(MOVIE_PATH) shouldBe "old"
                val link = links.findByFilePath(MOVIE_PATH).shouldNotBeNull()
                // So that nothing replaces it by itself.
                releases
                    .find(link.id)
                    .shouldNotBeNull()
                    .versionId
                    .shouldBeNull()
                history.find(ContentAccess.All).events.first().run {
                    kind shouldBe AcquisitionEventKind.RESTORED
                    userName shouldBe "Test0"
                }
                val new = recycledFiles().single()
                markOf(new.path) shouldBe "new"
                history.restore(new.id, everybody)
                markOf(MOVIE_PATH) shouldBe "new"
                markOf(recycledFiles().single().path) shouldBe "old"
            }
        }

        test("a file that can't be restored doesn't change whether it's kept") {
            val (fixture) = createReplaced()
            with(fixture) {
                val version = wanted
                    .find(ids("movie").single())
                    .shouldNotBeNull()
                    .versions
                    .single()
                playing += links.findByFilePath(MOVIE_PATH).shouldNotBeNull().id
                refuse(recycledFiles().single().id) shouldBe AcquisitionProblem.FILE_IN_USE
                wantedItems.find(version.id, version.metadataId)?.keepsFile shouldBe false
                playing.clear()
                history.restore(recycledFiles().single().id, everybody)
                wantedItems.find(version.id, version.metadataId)?.keepsFile shouldBe true
            }
        }

        test("a restored file is kept for all of its episodes") {
            with(ImportFixture(db, fs).prepare()) {
                val version = addVersion("show")
                val path = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01-E02.mkv"
                val name = "Dark.Harbor.S01E01E02.720p.WEB-DL.x264-GROUP"
                addReplaceable(path, ids("e1", "e2"), release = releaseOf(version.id, name))
                run(addEpisodeDownload("S01E01E02", items = ids("e1", "e2")) { it.copy(versionId = version.id) })
                history.restore(recycledFiles().single().id, everybody)
                ids("e1", "e2").forEach { wantedItems.find(version.id, it)?.keepsFile shouldBe true }
                wantedItems.find(version.id, ids("e3").single())?.keepsFile shouldNotBe true
            }
        }

        test("subtitles that came with the new file go with it") {
            with(ImportFixture(db, fs).prepare()) {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                val files = mapOf("$name.mkv" to createVideo(mark = "new"), "$name.de.srt" to "Hallo".encodeToByteArray())
                run(addDownload(name, "movie", ids("movie"), files))
                val subtitle = MOVIE_PATH.replace(".mkv", ".de.srt")
                filesIn("/movies") shouldContainExactlyInAnyOrder listOf(MOVIE_PATH, subtitle)
                history.restore(recycledFiles().single().id, everybody)
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                links.all() shouldHaveSize 1
                // They belong to the other one.
                val new = recycledFiles().single { it.parentId == null }.id
                history.restore(new, everybody, history.findInTheWay(new, ContentAccess.All).files)
                markOf(MOVIE_PATH) shouldBe "new"
                filesIn("/movies") shouldContainExactlyInAnyOrder listOf(MOVIE_PATH, subtitle)
            }
        }

        test("the history has the quality that was measured") {
            with(ImportFixture(db, fs).prepare()) {
                val name = "Quiet.River.2024.2160p.WEB-DL.x264-GROUP"
                val id = addDownload(name, "movie", ids("movie"), mapOf("$name.mkv" to createVideo(height = 1080)))
                run(id)
                val events = history.findOf(id, ContentAccess.All)
                events.first { it.kind == AcquisitionEventKind.IMPORTED }.quality shouldBe "1080p WEB-DL"
            }
        }

        test("the new file goes even when it has another name") {
            val (fixture) = createReplaced(oldPath = "/movies/Quiet River (2024)/movie.avi")
            with(fixture) {
                history.restore(recycledFiles().single().id, everybody)
                filesIn("/movies") shouldContainExactly listOf("/movies/Quiet River (2024)/movie.avi")
                markOf(recycledFiles().single().path) shouldBe "new"
                links.all() shouldHaveSize 1
            }
        }

        /** Somebody has put another file at this path, which a scan has seen. */
        suspend fun ImportFixture.exchange(path: String) {
            at(path).writeBytes(createVideo(megabytes = 2.0, mark = "mine"))
            val link = links.findByFilePath(at(path).toString()).shouldNotBeNull()
            links.replaceFile(MediaLinkVersion(link.id, at(path).fileSize(), at(path).getLastModifiedTime().toMillis()))
        }

        test("a file that somebody has put there since is only replaced once a person was shown it") {
            val (fixture) = createReplaced()
            with(fixture) {
                val old = recycledFiles().single().id
                history.findInTheWay(old, ContentAccess.All).files.shouldBeEmpty()
                exchange(MOVIE_PATH)
                refuse(old) shouldBe AcquisitionProblem.FILES_CHANGED
                val shown = history.findInTheWay(old, ContentAccess.All).files
                shown.single().run { name to sizeBytes } shouldBe ("Quiet River (2024).mkv" to 2_000_000L)

                at(MOVIE_PATH).writeBytes(createVideo(megabytes = 2.5, mark = "another"))
                shouldThrow<AcquisitionException> { history.restore(old, everybody, shown) }
                markOf(MOVIE_PATH) shouldBe "another"
                exchange(MOVIE_PATH)
                shouldThrow<AcquisitionException> { history.restore(old, everybody, shown) }.problem shouldBe
                    AcquisitionProblem.FILES_CHANGED
                markOf(MOVIE_PATH) shouldBe "mine"

                history.restore(old, everybody, history.findInTheWay(old, ContentAccess.All).files)
                markOf(MOVIE_PATH) shouldBe "old"
                markOf(recycledFiles().single().path) shouldBe "mine"
            }
        }

        test("a file at another path that somebody has exchanged is shown first as well") {
            val (fixture) = createReplaced(oldPath = "/movies/Quiet River (2024)/movie.avi")
            with(fixture) {
                exchange(MOVIE_PATH)
                val old = recycledFiles().single().id
                refuse(old) shouldBe AcquisitionProblem.FILES_CHANGED
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                history.restore(old, everybody, history.findInTheWay(old, ContentAccess.All).files)
                filesIn("/movies") shouldContainExactly listOf("/movies/Quiet River (2024)/movie.avi")
                markOf(recycledFiles().single().path) shouldBe "mine"
            }
        }

        test("an exchanged file stays when the old one was moved back by hand") {
            val (fixture) = createReplaced(oldPath = "/movies/Quiet River (2024)/movie.avi")
            with(fixture) {
                exchange(MOVIE_PATH)
                val old = recycledFiles().single()
                fs.getPath(old.path).moveTo(fs.getPath(old.originalPath))
                restart()
                library.finishInterrupted()
                history.finishInterruptedRestores()
                marksIn("/movies") shouldContainExactlyInAnyOrder listOf("mine", "old")
                recycledFiles().shouldBeEmpty()
            }
        }

        test("a file that the library doesn't know stays where it is") {
            val (fixture) = createReplaced(oldPath = "/movies/Quiet River (2024)/movie.avi")
            with(fixture) {
                fs.getPath("/movies/Quiet River (2024)/movie.avi").writeBytes(createVideo(mark = "private"))
                refuse(recycledFiles().single().id) shouldBe AcquisitionProblem.FILE_EXISTS
                markOf("/movies/Quiet River (2024)/movie.avi") shouldBe "private"
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("nothing is restored while the new file is played, the disk is gone or something is imported") {
            val (fixture) = createReplaced()
            with(fixture) {
                val file = recycledFiles().single().id
                playing += links.findByFilePath(MOVIE_PATH)!!.id
                refuse(file) shouldBe AcquisitionProblem.FILE_IN_USE
                playing.clear()
                library.isConnected = false
                refuse(file) shouldBe AcquisitionProblem.LIBRARY_DISCONNECTED
                library.isConnected = true
                addMovieDownload(id = "other")
                refuse(file) shouldBe AcquisitionProblem.IMPORT_RUNNING
                refuse(RecycledFileId("missing")) shouldBe AcquisitionProblem.FILE_GONE
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("the present file stays when the old one is gone from the disk") {
            val (fixture) = createReplaced()
            with(fixture) {
                val old = recycledFiles().single()
                val release = releases.find(links.findByFilePath(MOVIE_PATH)!!.id)
                fs.getPath(old.path).deleteExisting()
                refuse(old.id) shouldBe AcquisitionProblem.FILE_GONE
                markOf(MOVIE_PATH) shouldBe "new"
                releases.find(links.findByFilePath(MOVIE_PATH)!!.id)?.versionId shouldBe release?.versionId
            }
        }

        test("a title has a file again after a stop in the middle") {
            for (point in 0..12) {
                // One after the other in the same library, whose files change their places each time.
                val fixture = ImportFixture(db, fs)
                if (point == 0) {
                    fixture.prepare()
                    fixture.addReplaceable(MOVIE_PATH, ids("movie"))
                    fixture.run(fixture.addMovieDownload())
                }
                with(fixture) {
                    crashes.crashAt(point)
                    val file = recycledFiles().first().id
                    runCatching { history.restore(file, everybody) }
                    restart()
                    library.finishInterrupted()
                    history.finishInterruptedRestores()
                    fs.getPath(MOVIE_PATH).exists() shouldBe true
                    marksIn("/movies") shouldContainExactlyInAnyOrder listOf("new", "old")
                    links.findByFilePath(MOVIE_PATH).shouldNotBeNull().sizeBytes shouldBe
                        (if (markOf(MOVIE_PATH) == "old") 1_000_000L else 1_500_000L)
                }
            }
        }

        test("files are deleted when their time is over") {
            val (fixture) = createReplaced()
            with(fixture) {
                val path = fs.getPath(recycledFiles().single().path)
                clock.advance(6.days)
                history.cleanUp()
                path.exists() shouldBe true
                clock.advance(2.days)
                history.cleanUp()
                path.exists() shouldBe false
                recycledFiles().shouldBeEmpty()
                // The history stays, but offers nothing anymore.
                history
                    .find(ContentAccess.All)
                    .events
                    .mapNotNull { it.recycledFileId }
                    .shouldBeEmpty()
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("a file isn't deleted while an import is between it and the new one") {
            val fixture = ImportFixture(db, fs).prepare()
            with(fixture) {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                operations.beforeRename = { throw Crash() }
                runCatching { run(id) }
                file(id).step shouldBe ImportStep.RENAMED
                restart()
                clock.advance(30.days)
                operations.freeBytes = LITTLE_SPACE - 1
                history.cleanUp()
                markOf(recycledFiles().single().path) shouldBe "old"
                fs.getPath(MOVIE_PATH).exists() shouldBe false

                operations.beforeRename = {}
                recover(id)
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("a restore that was stopped is completed later when the disk isn't there at the start") {
            val (fixture) = createReplaced()
            with(fixture) {
                val old = recycledFiles().single().id
                crashes.crashAt(4)
                runCatching { history.restore(old, everybody) }
                fs.getPath(MOVIE_PATH).exists() shouldBe false
                restart()
                library.isConnected = false
                library.finishInterrupted()
                history.finishInterruptedRestores()
                fs.getPath(MOVIE_PATH).exists() shouldBe false
                library.isConnected = true
                history.cleanUp()
                markOf(MOVIE_PATH) shouldBe "new"
                markOf(recycledFiles().single().path) shouldBe "old"
            }
        }

        test("a nearly full disk doesn't wait for that, but at least a day") {
            val (fixture) = createReplaced()
            with(fixture) {
                operations.freeBytes = LITTLE_SPACE - 1
                history.cleanUp()
                clock.advance(23.hours)
                history.cleanUp()
                recycledFiles() shouldHaveSize 1
                clock.advance(2.hours)
                history.cleanUp()
                recycledFiles().shouldBeEmpty()
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("a nearly full disk keeps files whose replacement is missing or doesn't work") {
            val (fixture) = createReplaced()
            with(fixture) {
                clock.advance(2.days)
                operations.freeBytes = 0
                val link = links.findByFilePath(MOVIE_PATH).shouldNotBeNull()
                links.setLifecycleState(link.id, LifecycleState.NEW)
                history.cleanUp()
                recycledFiles() shouldHaveSize 1
                links.setLifecycleState(link.id, LifecycleState.READY)
                val new = fs.getPath(MOVIE_PATH)
                val content = new.readBytes()
                new.deleteExisting()
                history.cleanUp()
                recycledFiles() shouldHaveSize 1
                new.writeBytes(content)
                history.cleanUp()
                recycledFiles().shouldBeEmpty()
            }
        }

        test("a nearly full disk only loses as much as it needs, even when it says so later") {
            with(ImportFixture(db, fs).prepare()) {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val old = (1..3).map { number ->
                    val link = addReplaceable("/movies/Old $number.mkv", ids("movie"), createVideo(megabytes = 1.0))
                    clock.advance(1.hours)
                    library.recycle(RecycleRequest(link, ids("movie"), "Quiet River", keepsRecord = false))
                    link.filePath
                }
                clock.advance(2.days)
                // It never shows that anything was deleted.
                operations.freeBytes = LITTLE_SPACE - 1_500_000
                history.cleanUp()
                recycledFiles().map { it.originalPath } shouldBe listOf(old.last())
            }
        }

        test("nothing is deleted while the clock is wrong") {
            val (fixture) = createReplaced()
            with(fixture) {
                clock.advance(730.days)
                clockCheck.report("site.test", clock.now() - 730.days)
                operations.freeBytes = 0
                history.cleanUp()
                recycledFiles() shouldHaveSize 1
                clockCheck.report("site.test", clock.now())
                history.cleanUp()
                recycledFiles().shouldBeEmpty()
            }
        }
    })
