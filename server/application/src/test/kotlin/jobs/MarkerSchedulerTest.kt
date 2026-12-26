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
import anystream.db.MarkerDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindPooledTestDatabase
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.SETTING
import anystream.library.workers.LifecyclePublisher
import anystream.models.ContentAccess
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MetadataId
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityWaitingReason
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.fileVersion
import anystream.service.stream.markers.EpisodeSound
import anystream.service.stream.markers.MarkerDetector
import anystream.service.stream.markers.MarkerException
import io.kotest.assertions.nondeterministic.continually
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MarkerSchedulerTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val fs by bindFileSystem()
        val library by bindForTest({ TestLibrary(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val dao by bindForTest({ MarkerDao(db) })
        val failures by bindForTest({ BackgroundFailureDao(db) })
        val pause by bindForTest({ createPause(db) })
        val lifecycle by bindForTest({ LifecyclePublisher() })

        /** The content of the files that were analyzed. */
        val analyzed = CopyOnWriteArrayList<String>()

        /** Each episode with those that it was compared with. */
        val compared = CopyOnWriteArrayList<Pair<Int, List<Int>>>()
        var isEncoding = false
        var onAnalyze: suspend (Path) -> Unit = {}
        var onCompare: () -> Unit = {}
        val detector = mockk<MarkerDetector> {
            coEvery { isAvailable() } returns true
            // The sound of an episode is the number in its file.
            coEvery { listen(any()) } coAnswers {
                val content = firstArg<Path>().readText()
                analyzed += content
                onAnalyze(firstArg())
                EpisodeSound(intArrayOf(content.filter { it.isDigit() }.toInt()), IntArray(0), 0.seconds)
            }
            coEvery { findFilmCredits(any()) } coAnswers {
                analyzed += firstArg<Path>().readText()
                onAnalyze(firstArg())
                MediaMarker(MediaMarkerType.CREDITS, 80.seconds, 90.seconds)
            }
            every { compare(any(), any()) } answers {
                fun EpisodeSound.number() =
                    java.nio.ByteBuffer
                        .wrap(toByteArray())
                        .getInt(12)
                val number = firstArg<EpisodeSound>().number()
                onCompare()
                compared += number to secondArg<List<EpisodeSound>>().map { it.number() }
                listOf(MediaMarker(MediaMarkerType.INTRO, number.seconds, (number + 60).seconds))
            }
        }
        val manager = mockk<TranscodeSessionManager> { every { isEncodingVideo } answers { isEncoding } }

        beforeTest {
            analyzed.clear()
            compared.clear()
            isEncoding = false
            onAnalyze = {}
            onCompare = {}
            fs.getPath("/media").createDirectories()
        }

        fun file(id: MediaLinkId): Path = fs.getPath("/media/$id")

        suspend fun prepareFile(
            id: MediaLinkId,
            content: String,
        ) {
            file(id).writeText(content)
            mediaLinkDao.setLifecycleState(id, LifecycleState.READY)
        }

        suspend fun links(title: String) = mediaLinkDao.findByMetadataId(MetadataId(title), ContentAccess.All).map { it.id }

        suspend fun link(title: String) = links(title).first()

        /** A show with one season, whose files contain the numbers of their episodes. */
        suspend fun addSeason(
            show: String,
            episodes: Int,
            files: Int = episodes,
        ) {
            library.addShow(show, mapOf(1 to episodes), hasFile = { _, episode -> episode <= files })
            for (episode in 1..files) prepareFile(link("$show-s1e$episode"), "$show $episode")
        }

        suspend fun markers(id: MediaLinkId) = dao.findMarkers(id, file(id).fileVersion())

        suspend fun runScheduler(
            maxFiles: Int = 1,
            block: suspend (MarkerScheduler) -> Unit,
        ) = coroutineScope {
            val work = BackgroundWork(manager, pause, maxFiles).apply { pollInterval = 10.milliseconds }
            val scheduler = MarkerScheduler(detector, dao, failures, SettingsDao(db), work, lifecycle, fs)
            val job = launch(Dispatchers.IO) { scheduler.run() }
            try {
                block(scheduler)
            } finally {
                job.cancelAndJoin()
                scheduler.currentFiles.shouldBeEmpty()
            }
        }

        suspend fun awaitAnalyzed(vararg contents: String) {
            eventually(5.seconds) { analyzed.shouldContainExactlyInAnyOrder(*contents) }
            continually(200.milliseconds) { analyzed.shouldContainExactlyInAnyOrder(*contents) }
        }

        suspend fun setEnabled(isEnabled: Boolean) {
            db
                .update(SETTING)
                .set(SETTING.VALUE, "$isEnabled")
                .where(SETTING.KEY.eq("markers.enabled"))
                .execute() shouldBe 1
        }

        test("episodes are compared with their neighbors, and only once") {
            addSeason("a", episodes = 8)
            runScheduler { awaitAnalyzed(*Array(8) { "a ${it + 1}" }) }
            compared.shouldContainExactlyInAnyOrder(
                1 to listOf(2, 3, 4, 5, 6),
                2 to listOf(1, 3, 4, 5, 6),
                3 to listOf(2, 4, 1, 5, 6),
                4 to listOf(3, 5, 2, 6, 1),
                5 to listOf(4, 6, 3, 7, 2),
                6 to listOf(5, 7, 4, 8, 3),
                7 to listOf(6, 8, 5, 4, 3),
                8 to listOf(7, 6, 5, 4, 3),
            )
            markers(link("a-s1e3")) shouldBe listOf(MediaMarker(MediaMarkerType.INTRO, 3.seconds, 63.seconds))

            compared.clear()
            analyzed.clear()
            runScheduler { awaitAnalyzed() }
            compared.shouldBeEmpty()
        }

        test("a new episode only changes its neighbors") {
            addSeason("a", episodes = 10, files = 9)
            runScheduler { awaitAnalyzed(*Array(9) { "a ${it + 1}" }) }
            compared.clear()
            runScheduler {
                val id = library.addFile(MetadataId("a-s1e10"), MetadataId("a"))
                prepareFile(id, "a 10")
                lifecycle.emit(LifecycleEvent.Enriched(id))
                eventually(5.seconds) { markers(id).size shouldBe 1 }
            }
            analyzed.last() shouldBe "a 10"
            // The new one is last, it would be compared again after an interruption.
            compared.map { it.first } shouldContainExactly listOf(8, 9, 10)
        }

        test("seasons need three different episodes") {
            addSeason("a", episodes = 2)
            val copy = library.addFile(MetadataId("a-s1e1"), MetadataId("a"))
            prepareFile(copy, "a 1")
            library.addShow("b", mapOf(1 to 2, 2 to 1))
            listOf("b-s1e1", "b-s1e2", "b-s2e1").forEach { prepareFile(link(it), "b 1") }
            runScheduler { awaitAnalyzed() }
        }

        test("other files of the same episode are no neighbors") {
            addSeason("a", episodes = 3)
            prepareFile(library.addFile(MetadataId("a-s1e2"), MetadataId("a")), "a 20")
            runScheduler { eventually(5.seconds) { compared.size shouldBe 4 } }
            compared.toMap().run {
                getValue(1).size shouldBe 2
                getValue(2) shouldBe listOf(1, 3)
                getValue(20) shouldBe listOf(1, 3)
            }
        }

        test("files that share an episode are neither neighbors of each other nor together") {
            addSeason("a", episodes = 5)
            prepareFile(library.addFile(listOf(MetadataId("a-s1e1"), MetadataId("a-s1e2")), MetadataId("a")), "a 12")
            runScheduler { eventually(5.seconds) { compared.size shouldBe 6 } }
            compared.toMap().run {
                getValue(12).shouldContainExactlyInAnyOrder(3, 4, 5)
                getValue(1).shouldContainExactlyInAnyOrder(2, 3, 4, 5)
                listOf(3, 4, 5).forEach { getValue(it).shouldContainExactlyInAnyOrder(listOf(1, 2, 3, 4, 5) - it) }
            }

            // Only two different ones.
            library.addShow("b", mapOf(1 to 3), hasFile = { _, episode -> episode > 1 })
            for (episode in 2..3) prepareFile(link("b-s1e$episode"), "b $episode")
            prepareFile(library.addFile(listOf(MetadataId("b-s1e1"), MetadataId("b-s1e2")), MetadataId("b")), "b 12")
            analyzed.clear()
            runScheduler { awaitAnalyzed() }
        }

        test("finished titles are only read again when a scan finds another version") {
            library.addMovie("film")
            val film = link("film").also { prepareFile(it, "film") }

            fun saveVersion() {
                val (size, time) = file(film).fileVersion().split("-")
                db.execute("UPDATE media_link SET size_bytes = ?, modified_at = ?", size.toLong(), time.toLong())
            }
            saveVersion()
            runScheduler { awaitAnalyzed("film") }
            file(film).writeText("director's cut")
            runScheduler { awaitAnalyzed("film") }
            saveVersion()
            runScheduler { awaitAnalyzed("film", "director's cut") }
        }

        test("missing files are not analyzed or compared") {
            addSeason("a", episodes = 5)
            addSeason("b", episodes = 3)
            library.addMovie("film")
            prepareFile(link("film"), "film")
            // Their folder can still exist on another disk.
            mediaLinkDao.markMissing(listOf("a-s1e2", "b-s1e1", "film").map { "/media/${link(it)}" }, now = 1)
            runScheduler { awaitAnalyzed("a 1", "a 3", "a 4", "a 5") }
            compared.toMap().getValue(1).shouldContainExactlyInAnyOrder(3, 4, 5)
        }

        test("a replaced file loses its markers and is analyzed again") {
            addSeason("a", episodes = 3)
            library.addMovie("film")
            val film = link("film").also { prepareFile(it, "film") }
            runScheduler { awaitAnalyzed("a 1", "a 2", "a 3", "film") }
            val episode = link("a-s1e2")
            listOf(episode, film).forEach { markers(it).size shouldBe 1 }

            file(episode).writeText("another 5")
            file(film).writeText("director's cut")
            listOf(episode, film).forEach { markers(it).shouldBeEmpty() }
            runScheduler { awaitAnalyzed("a 1", "a 2", "a 3", "film", "another 5", "director's cut") }
            markers(episode) shouldBe listOf(MediaMarker(MediaMarkerType.INTRO, 5.seconds, 65.seconds))
            markers(film).size shouldBe 1
        }

        test("a file that is matched to another season is compared there without reading it again") {
            addSeason("a", episodes = 3)
            library.addShow("b", mapOf(1 to 3), hasFile = { _, episode -> episode < 3 })
            for (episode in 1..2) prepareFile(link("b-s1e$episode"), "b 5$episode")
            runScheduler { awaitAnalyzed("a 1", "a 2", "a 3") }
            compared.clear()
            val moved = link("a-s1e3")
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(moved, MetadataId("b-s1e3"), MetadataId("b")))
            runScheduler { awaitAnalyzed("a 1", "a 2", "a 3", "b 51", "b 52") }
            compared.map { it.first }.shouldContainExactlyInAnyOrder(3, 51, 52)
        }

        test("files that can't be analyzed are tried once, those that can't be read again") {
            addSeason("a", episodes = 4)
            library.addMovie("film")
            prepareFile(link("film"), "film")
            onAnalyze = { if (it.name in listOf(link("a-s1e4").value, link("film").value)) throw MarkerException("broken") }
            runScheduler { awaitAnalyzed("a 1", "a 2", "a 3", "a 4", "film") }
            compared.map { it.first }.shouldContainExactlyInAnyOrder(1, 2, 3)
            runScheduler { awaitAnalyzed("a 1", "a 2", "a 3", "a 4", "film") }

            analyzed.clear()
            addSeason("b", episodes = 3)
            val copied = link("b-s1e3")
            onAnalyze = { if (it.name == copied.value) it.writeText("b 33") }
            runScheduler { awaitAnalyzed("b 1", "b 2", "b 3") }
            markers(copied).shouldBeEmpty()
            onAnalyze = {}
            runScheduler { awaitAnalyzed("b 1", "b 2", "b 3", "b 33") }
            markers(copied).size shouldBe 1

            // On a disk that is gone.
            listOf("b-s1e1", "a-s1e1").forEach { file(link(it)).deleteExisting() }
            runScheduler { awaitAnalyzed("b 1", "b 2", "b 3", "b 33") }
        }

        test("a season continues without a file whose analysis was ended, which is tried again") {
            addSeason("a", episodes = 4)
            onAnalyze = { if (it.readText() == "a 2") throw IOException("ffmpeg was killed") }
            runScheduler { eventually(5.seconds) { compared.map { it.first }.shouldContainExactlyInAnyOrder(1, 3, 4) } }
            onAnalyze = {}
            compared.clear()
            runScheduler { eventually(5.seconds) { compared.map { it.first }.shouldContainExactlyInAnyOrder(1, 2, 3, 4) } }
            analyzed.count { it == "a 2" } shouldBe 2
            analyzed.size shouldBe 5
        }

        test("other problems and removed files don't stop the remaining titles") {
            addSeason("old", episodes = 3)
            addSeason("new", episodes = 3)
            var isBroken = true
            val removed = link("new-s1e1")
            onAnalyze = {
                if (it.name == removed.value) {
                    if (isBroken) throw IOException("disk") else mediaLinkDao.deleteById(removed)
                }
            }
            repeat(2) {
                runScheduler { eventually(5.seconds) { markers(link("old-s1e1")).size shouldBe 1 } }
                isBroken = false
            }
        }

        test("an interrupted season continues with what is missing") {
            addSeason("a", episodes = 3)
            onAnalyze = { if (it.readText() == "a 2") awaitCancellation() }
            runScheduler { eventually(5.seconds) { ("a 2" in analyzed) shouldBe true } }
            val before = analyzed.toList()
            onAnalyze = {}
            runScheduler { eventually(5.seconds) { compared.size shouldBe 3 } }
            analyzed.drop(before.size).shouldContainExactlyInAnyOrder(listOf("a 1", "a 2", "a 3") - (before - "a 2").toSet())
        }

        test("players that need the processor come first, and it can be turned off") {
            addSeason("a", episodes = 3)
            isEncoding = true
            runScheduler {
                awaitAnalyzed()
                isEncoding = false
                awaitAnalyzed("a 1", "a 2", "a 3")
            }
            setEnabled(false)
            addSeason("b", episodes = 3)
            runScheduler { awaitAnalyzed("a 1", "a 2", "a 3") }
        }

        test("comparing waits for players, too") {
            addSeason("a", episodes = 4)
            onCompare = { isEncoding = true }
            runScheduler {
                eventually(5.seconds) { compared.size shouldBe 1 }
                continually(200.milliseconds) { compared.size shouldBe 1 }
                onCompare = {}
                isEncoding = false
                eventually(5.seconds) { compared.size shouldBe 4 }
            }
        }

        test("turning it off stops in the middle of a season, which continues later") {
            addSeason("a", episodes = 4)
            onAnalyze = { if (analyzed.size == 2) setEnabled(false) }
            runScheduler {
                eventually(5.seconds) { analyzed.size shouldBe 2 }
                continually(300.milliseconds) { analyzed.size shouldBe 2 }
            }
            compared.shouldBeEmpty()

            onAnalyze = {}
            setEnabled(true)
            onCompare = { runBlocking { setEnabled(false) } }
            runScheduler {
                eventually(5.seconds) { compared.size shouldBe 1 }
                continually(300.milliseconds) { compared.size shouldBe 1 }
            }
            analyzed.size shouldBe 4

            onCompare = {}
            setEnabled(true)
            compared.clear()
            // The first one is a neighbor of the others, like after every interruption.
            runScheduler { eventually(5.seconds) { compared.map { it.first } shouldContainExactly listOf(1, 2, 3, 4) } }
            analyzed.size shouldBe 4
        }

        test("several titles are analyzed at the same time") {
            listOf("a", "b", "c").forEach { addSeason(it, episodes = 3) }
            val areAllRunning = CompletableDeferred<Unit>()
            onAnalyze = {
                if (analyzed.map { content -> content.first() }.toSet().size == 3) areAllRunning.complete(Unit)
                areAllRunning.await()
            }
            runScheduler(maxFiles = 3) { eventually(5.seconds) { compared.size shouldBe 9 } }
            analyzed.size shouldBe 9
        }

        test("what was found is deleted with the file") {
            library.addMovie("film")
            val film = link("film").also { prepareFile(it, "film") }
            runScheduler { eventually(5.seconds) { markers(film).size shouldBe 1 } }
            db.deleteFrom(MEDIA_LINK).execute()
            dao.findCandidates().shouldBeEmpty()
            dao.findMarkers(film, file(film).fileVersion()).shouldBeEmpty()
            dao.findFingerprint(film) shouldBe null
        }

        test("each file counts, and those that fail can be tried once more") {
            addSeason("a", episodes = 4)
            library.addMovie("film")
            prepareFile(link("film"), "film")
            val broken = link("a-s1e4")
            onAnalyze = { if (it.name == broken.value) throw MarkerException("no audio") }
            runScheduler { scheduler ->
                eventually(5.seconds) { compared.size shouldBe 3 }
                eventually(5.seconds) { scheduler.state.value.run { succeeded to failed } shouldBe (4 to 1) }
                failures.find(ActivityKind.MARKERS).single().run {
                    mediaLinkId shouldBe broken
                    message shouldBe "no audio"
                }
                onAnalyze = {}
                scheduler.retry(listOf(broken))
                eventually(5.seconds) { markers(broken).size shouldBe 1 }
                failures.find(ActivityKind.MARKERS).shouldBeEmpty()
                analyzed.size shouldBe 6
            }
        }

        test("a pause stops a season after the current file") {
            addSeason("a", episodes = 4)
            onAnalyze = { if (analyzed.size == 2) pause.set(ActivityPauseRequest(isPaused = true)) }
            runScheduler { scheduler ->
                eventually(5.seconds) { scheduler.state.value.waiting shouldBe ActivityWaitingReason.PAUSED }
                continually(200.milliseconds) { analyzed.size shouldBe 2 }
                scheduler.state.value.run { done to total } shouldBe (2 to 4)
                pause.set(ActivityPauseRequest(isPaused = false))
                eventually(5.seconds) { compared.size shouldBe 4 }
            }
        }
    })
