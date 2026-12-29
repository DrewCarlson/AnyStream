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

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ImportStep
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import java.io.IOException
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.moveTo
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class LibraryImporterTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        fun ImportFixture.createImporter(scope: CoroutineScope) =
            LibraryImporter(downloads, dao, states, library, history, scope).also {
                it.waitingTime = 20.milliseconds
                it.analyzingTime = 20.milliseconds
                it.searchTime = 100.milliseconds
            }

        suspend fun withFixture(action: suspend ImportFixture.(CoroutineScope) -> Unit) {
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            try {
                ImportFixture(db, fs).prepare().action(scope)
            } finally {
                scope.cancel()
            }
        }

        test("an import runs in the background, however often it's asked for") {
            withFixture { scope ->
                val importer = createImporter(scope)
                val id = addMovieDownload()
                repeat(5) { importer.request(id) }
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
            }
        }

        test("what is missing is tried again by itself") {
            withFixture { scope ->
                contents.isUnreachable = true
                val importer = createImporter(scope)
                val id = addMovieDownload()
                importer.request(id)
                eventually(5.seconds) { row(id).waitingReason shouldBe AcquisitionWaitingReason.CLIENT_UNREACHABLE }
                contents.isUnreachable = false
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
            }
        }

        test("files that the client still renames are waited for, also subtitles") {
            withFixture { scope ->
                val importer = createImporter(scope)
                val id = addDownload(
                    release = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP",
                    titleId = "movie",
                    items = ids("movie"),
                    files = mapOf("Quiet.River.mkv" to createVideo(mark = "new"), "Quiet.River.en.srt" to "text".encodeToByteArray()),
                )

                fun rename(
                    from: String,
                    to: String,
                ) = fs.getPath("/downloads/$id/$from").moveTo(fs.getPath("/downloads/$id/$to"))
                rename("Quiet.River.mkv", "Quiet.River.mkv.!qB")
                rename("Quiet.River.en.srt", "Quiet.River.en.srt.!qB")
                importer.request(id)
                delay(150.milliseconds)
                row(id).state shouldBe AcquisitionState.IMPORTING
                rename("Quiet.River.mkv.!qB", "Quiet.River.mkv")
                eventually(5.seconds) { filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH) }
                row(id).state shouldBe AcquisitionState.IMPORTING
                rename("Quiet.River.en.srt.!qB", "Quiet.River.en.srt")
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH.replace(".mkv", ".en.srt"), MOVIE_PATH)
            }
        }

        test("a download that is moved meanwhile is imported from its new folder") {
            withFixture { scope ->
                val importer = createImporter(scope)
                val id = addMovieDownload()
                fs.getPath("/downloads/$id").moveTo(fs.getPath("/downloads/moved"))
                importer.request(id)
                delay(150.milliseconds)
                row(id).state shouldBe AcquisitionState.IMPORTING
                contents.folders[id.value] = "/downloads/moved"
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
                row(id).folder shouldBe "/downloads/moved"
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("files that stay away need a person after a while") {
            withFixture { scope ->
                val importer = createImporter(scope).also { it.searchTime = 10.milliseconds }
                val id = addMovieDownload()
                fs.getPath(downloaded(id).single()).deleteExisting()
                importer.request(id)
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.NEEDS_ATTENTION }
                row(id).reason shouldBe AcquisitionReason.FOLDER_NOT_FOUND
                filesIn("/movies").shouldBeEmpty()
            }
        }

        test("the start completes files at a step in between, and goes on with the rest") {
            withFixture { scope ->
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                // Between the old file and the new one.
                operations.beforeRename = { throw Crash() }
                runCatching { run(id) }
                filesIn("/movies").none { it == MOVIE_PATH } shouldBe true
                file(id).step shouldBe ImportStep.RENAMED

                operations.beforeRename = {}
                restart()
                contents.isUnreachable = true
                val importer = createImporter(scope)
                importer.start()
                // A scan that runs from now on finds everything in place.
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                markOf(MOVIE_PATH) shouldBe "new"
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
            }
        }

        test("a cancelled import leaves no half files") {
            withFixture { scope ->
                val old = addReplaceable(MOVIE_PATH, ids("movie"))
                val importer = createImporter(scope)
                val id = addMovieDownload()
                playing += old.id
                importer.waitingTime = 1.hours
                importer.request(id)
                eventually(5.seconds) { row(id).waitingReason shouldBe AcquisitionWaitingReason.FILE_IN_USE }
                importer.cancel(id)
                playing.clear()
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                markOf(MOVIE_PATH) shouldBe "old"
                recycledFiles().shouldBeEmpty()

                // Asking for it again is a new import.
                importer.waitingTime = 20.milliseconds
                importer.request(id)
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("a person can allow to replace a file") {
            withFixture { scope ->
                fs.getPath(MOVIE_PATH).createParentDirectories().writeBytes(createVideo(mark = "private"))
                val importer = createImporter(scope)
                val id = addMovieDownload()
                importer.request(id)
                eventually(5.seconds) { row(id).reason shouldBe AcquisitionReason.FILE_EXISTS }
                states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING)
                importer.request(id, targets.findInPlace(row(id)))
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        test("unexpected errors end with a person, not in a loop") {
            withFixture { scope ->
                operations.beforeRename = { error("Something is wrong") }
                operations.canLink = false
                val importer = createImporter(scope)
                val id = addMovieDownload()
                importer.request(id)
                eventually(5.seconds) {
                    row(id).run { state to reason } shouldBe (AcquisitionState.NEEDS_ATTENTION to AcquisitionReason.CLIENT_ERROR)
                }
            }
        }

        test("a cancelled download leaves nothing behind, also when its disk is away") {
            withFixture { scope ->
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                // Between the old file and the new one.
                operations.beforeRename = { throw Crash() }
                runCatching { run(id) }
                file(id).step shouldBe ImportStep.RENAMED
                states.move(id, AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.NOT_WRITABLE)
                operations.beforeRename = { throw IOException("Read-only file system") }
                library.isConnected = false
                createImporter(scope).cancel(id)
                states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.CANCELLED)
                file(id).step shouldBe ImportStep.RENAMED

                // It's back after the next start.
                library.isConnected = true
                createImporter(scope).start()
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                markOf(MOVIE_PATH) shouldBe "old"
                file(id).step shouldBe ImportStep.PLANNED
            }
        }

        test("an import goes on after an error that couldn't be stored") {
            withFixture { scope ->
                val id = addMovieDownload()
                operations.canLink = false
                var attempts = 0
                operations.beforeRename = {
                    attempts++
                    // By then, it should have been given up several times.
                    if (attempts <= 6) error("Something is wrong")
                }
                // That can't be stored either.
                db.execute(
                    "CREATE TRIGGER full BEFORE UPDATE ON acquisition WHEN NEW.state = 'NEEDS_ATTENTION' " +
                        "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END",
                )
                createImporter(scope).request(id)
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
                attempts shouldBe 7
            }
        }

        test("an import that nobody works on is resumed, but not one that was just cancelled") {
            withFixture { scope ->
                val time = TestTimeSource()
                val importer = createImporter(scope).also { it.timeSource = time }
                val id = addMovieDownload()
                importer.cancel(id)
                importer.resume(id)
                delay(100.milliseconds)
                row(id).state shouldBe AcquisitionState.IMPORTING
                // Its state should be another one by now.
                time += 1.minutes
                importer.resume(id)
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
            }
        }

        test("one that can't be finished at the start doesn't stop the others") {
            withFixture { scope ->
                addReplaceable(MOVIE_PATH, ids("movie"))
                val broken = addMovieDownload(id = "broken")
                val id = addEpisodeDownload("S01E01", items = ids("e1"))
                operations.beforeRename = { throw Crash() }
                runCatching { run(broken) }
                restart()
                // Moving files that were interrupted fails as well.
                db.execute("ALTER TABLE recycled_file RENAME TO away")
                operations.beforeRename = {}
                val importer = createImporter(scope)
                importer.start()
                eventually(5.seconds) { row(id).state shouldBe AcquisitionState.SEEDING }
                db.execute("ALTER TABLE away RENAME TO recycled_file")
            }
        }
    })
