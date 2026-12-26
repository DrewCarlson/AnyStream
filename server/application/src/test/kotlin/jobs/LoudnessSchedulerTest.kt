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
package anystream.jobs

import anystream.commands.LifecycleEvent
import anystream.db.BackgroundFailureDao
import anystream.db.LoudnessDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.SETTING
import anystream.library.workers.LifecyclePublisher
import anystream.models.TrackLoudness
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityWaitingReason
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.fileVersion
import anystream.service.stream.music.LoudnessException
import anystream.service.stream.music.LoudnessMeter
import io.kotest.assertions.nondeterministic.continually
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LoudnessSchedulerTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ LoudnessDao(db) })
        val failures by bindForTest({ BackgroundFailureDao(db) })
        val pause by bindForTest({ createPause(db) })
        val lifecycle by bindForTest({ LifecyclePublisher() })

        /** The content of the files that were measured. */
        val measured = CopyOnWriteArrayList<String>()
        var isEncoding = false
        var onMeasure: (Path) -> Unit = {}
        val meter = mockk<LoudnessMeter> {
            coEvery { isAvailable() } returns true
            coEvery { measure(any()) } answers {
                measured += firstArg<Path>().readText()
                onMeasure(firstArg())
                TrackLoudness(-6.0, 0.9)
            }
        }
        val manager = mockk<TranscodeSessionManager> { every { isEncodingVideo } answers { isEncoding } }

        beforeTest {
            measured.clear()
            isEncoding = false
            onMeasure = {}
            fs.getPath("/media").createDirectories()
        }

        /** The files contain the name of the album and their number. */
        suspend fun addAlbum(
            name: String,
            tracks: Int,
        ): List<Path> {
            val known = dao.findCandidates(1).map { it.id }
            library.addAlbum(name, tracks = tracks)
            db.execute("UPDATE media_link SET lifecycle_state = 'READY'")
            return dao
                .findCandidates(1)
                .filter { it.id !in known }
                .mapIndexed { index, track -> fs.getPath(track.filePath).apply { writeText("$name ${index + 1}") } }
        }

        suspend fun runScheduler(
            maxFiles: Int = 1,
            block: suspend (LoudnessScheduler) -> Unit,
        ) = coroutineScope {
            val work = BackgroundWork(manager, pause, maxFiles).apply { pollInterval = 10.milliseconds }
            val scheduler = LoudnessScheduler(meter, dao, failures, SettingsDao(db), work, lifecycle, fs)
            val job = launch(Dispatchers.IO) { scheduler.run() }
            try {
                block(scheduler)
            } finally {
                job.cancelAndJoin()
                scheduler.currentFiles.shouldBeEmpty()
            }
        }

        suspend fun awaitMeasured(vararg contents: String) {
            eventually(5.seconds) { measured.shouldContainExactlyInAnyOrder(*contents) }
            continually(200.milliseconds) { measured.shouldContainExactlyInAnyOrder(*contents) }
        }

        test("every file is measured once, and again when it is replaced") {
            val files = addAlbum("a", tracks = 2)
            runScheduler { awaitMeasured("a 1", "a 2") }
            dao.findCandidates(1).map { it.fileVersion }.toSet() shouldBe files.map { it.fileVersion() }.toSet()

            measured.clear()
            files[0].writeText("another file")
            runScheduler { awaitMeasured("another file") }
        }

        test("a new album is noticed, but waits while a player needs the processor") {
            runScheduler {
                isEncoding = true
                addAlbum("a", tracks = 1)
                lifecycle.emit(LifecycleEvent.Enriched(dao.findCandidates(1).single().id))
                awaitMeasured()
                isEncoding = false
                awaitMeasured("a 1")
            }
        }

        test("a file that can't be read now is tried again, without keeping the others from their turn") {
            addAlbum("a", tracks = 2)
            onMeasure = { if (it.readText() == "a 1") throw IOException("stopped") }
            runScheduler { awaitMeasured("a 1", "a 2") }
            measured.clear()
            onMeasure = {}
            runScheduler { awaitMeasured("a 1") }
        }

        test("nothing is measured when it is turned off") {
            addAlbum("a", tracks = 1)
            db
                .update(SETTING)
                .set(SETTING.VALUE, "false")
                .where(SETTING.KEY.eq("loudness.enabled"))
                .execute() shouldBe 1
            runScheduler { awaitMeasured() }
        }

        test("a file that can't be analyzed is tried once more when somebody wants that") {
            addAlbum("a", tracks = 2)
            onMeasure = { if (it.readText() == "a 1") throw LoudnessException("broken", known = TrackLoudness()) }
            runScheduler { scheduler ->
                awaitMeasured("a 1", "a 2")
                failures.find(ActivityKind.LOUDNESS).map { it.message } shouldBe listOf("broken")
                scheduler.state.value.run { succeeded to failed } shouldBe (1 to 1)

                scheduler.retry(failures.findIds(ActivityKind.LOUDNESS))
                awaitMeasured("a 1", "a 2", "a 1")
                // It is known already.
                scheduler.state.value.failed shouldBe 1

                onMeasure = {}
                scheduler.retry(failures.findIds(ActivityKind.LOUDNESS))
                awaitMeasured("a 1", "a 2", "a 1", "a 1")
                eventually(5.seconds) { failures.find(ActivityKind.LOUDNESS).shouldBeEmpty() }
            }
        }

        test("nothing new is measured while it is paused, but what is left is known") {
            addAlbum("a", tracks = 3)
            pause.set(ActivityPauseRequest(isPaused = true))
            runScheduler { scheduler ->
                eventually(5.seconds) { scheduler.state.value.total shouldBe 3 }
                scheduler.state.value.waiting shouldBe ActivityWaitingReason.PAUSED
                awaitMeasured()
                pause.set(ActivityPauseRequest(isPaused = false))
                awaitMeasured("a 1", "a 2", "a 3")
                eventually(5.seconds) { scheduler.state.value.startedAt shouldBe null }
                scheduler.state.value.succeeded shouldBe 3
            }
        }
    })
