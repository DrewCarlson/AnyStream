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
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.SettingsDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindPooledTestDatabase
import anystream.db.tables.references.SETTING
import anystream.library.observability.NotificationBus
import anystream.library.workers.LifecyclePublisher
import anystream.media.scanner.MediaFileScanner
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityWaitingReason
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.fileVersion
import anystream.service.stream.preview.PreviewException
import anystream.service.stream.preview.PreviewGenerator
import anystream.service.stream.preview.PreviewInterruptedException
import io.kotest.assertions.nondeterministic.continually
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PreviewSchedulerTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val fs by bindFileSystem()
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val libraryDao by bindForTest({ LibraryDao(db) })
        val failures by bindForTest({ BackgroundFailureDao(db) })
        val pause by bindForTest({ createPause(db) })
        val lifecycle by bindForTest({ LifecyclePublisher() })
        val store by bindForTest({ PreviewStore(fs.getPath("/data")) })
        val removedLinks = MutableSharedFlow<MediaLinkId>()
        val scanner = mockk<MediaFileScanner> { every { this@mockk.removedLinks } returns removedLinks }
        val generated = CopyOnWriteArrayList<String>()
        var isEncoding = false
        var hasFfmpeg = true
        var directory = DirectoryId("")

        /** What happens instead of running ffmpeg. */
        var onGenerate: suspend (name: String, target: Path) -> Unit = { _, _ -> }
        val generator = mockk<PreviewGenerator> {
            coEvery { isAvailable() } answers { hasFfmpeg }
            coEvery { this@mockk.generate(any(), any()) } coAnswers {
                val name = firstArg<Path>().fileName.toString()
                generated += name
                onGenerate(name, secondArg())
                secondArg<Path>().writeText("pictures of ${firstArg<Path>().readText()}")
            }
        }
        val manager = mockk<TranscodeSessionManager> { every { isEncodingVideo } answers { isEncoding } }

        beforeTest {
            generated.clear()
            isEncoding = false
            hasFfmpeg = true
            onGenerate = { _, _ -> }
            fs.getPath("/movies").createDirectories()
            directory = libraryDao.insertDirectory(null, libraryDao.insertLibrary(MediaKind.MOVIE).id, "/movies").id
        }

        suspend fun addVideo(
            name: String,
            age: Int = 0,
            state: LifecycleState = LifecycleState.READY,
            descriptor: Descriptor = Descriptor.VIDEO,
        ): MediaLinkId {
            val id = MediaLinkId(name)
            val time = Instant.fromEpochSeconds(1_700_000_000) - age.hours
            val file = fs.getPath("/movies/$name").apply { writeText(name) }
            mediaLinkDao.insertLink(
                MediaLink(
                    id = id,
                    directoryId = directory,
                    filePath = "$file",
                    descriptor = descriptor,
                    mediaKind = MediaKind.MOVIE,
                    type = MediaLinkType.LOCAL,
                    createdAt = time,
                    updatedAt = time,
                ),
            )
            mediaLinkDao.setLifecycleState(id, state)
            return id
        }

        fun hasPreviews(id: MediaLinkId) = store.hasPreviews(id, fs.getPath("/movies/$id").fileVersion())

        suspend fun runScheduler(
            maxFiles: Int = 1,
            block: suspend (PreviewScheduler) -> Unit,
        ) = coroutineScope {
            val scheduler = PreviewScheduler(
                generator,
                store,
                mediaLinkDao,
                libraryDao,
                failures,
                SettingsDao(db),
                BackgroundWork(manager, pause, maxFiles).apply { pollInterval = 10.milliseconds },
                lifecycle,
                PreviewActivityTracker(NotificationBus(), CoroutineScope(Dispatchers.Default)),
                scanner,
                fs,
            ).apply { minListInterval = 0.seconds }
            val job = launch(Dispatchers.IO) { scheduler.run() }
            try {
                block(scheduler)
            } finally {
                job.cancelAndJoin()
            }
        }

        suspend fun awaitGenerated(vararg names: String) {
            eventually(5.seconds) { generated.shouldContainExactly(*names) }
            continually(200.milliseconds) { generated.shouldContainExactly(*names) }
        }

        test("videos are processed once, newest first and one after the other") {
            addVideo("old.mkv", age = 2)
            val new = addVideo("new.mkv")
            addVideo("middle.mkv", age = 1)
            addVideo("song.mp3", descriptor = Descriptor.AUDIO)
            addVideo("unknown.mkv", state = LifecycleState.MATCHED)
            var running = 0
            onGenerate = { _, _ ->
                (++running) shouldBe 1
                delay(20.milliseconds)
                running--
            }
            runScheduler { awaitGenerated("new.mkv", "middle.mkv", "old.mkv") }
            hasPreviews(new) shouldBe true
            store.file(new).readText() shouldBe "pictures of new.mkv"

            generated.clear()
            runScheduler { awaitGenerated() }
        }

        test("replaced videos get new pictures, also when they are older") {
            val id = addVideo("a.mkv")
            runScheduler { awaitGenerated("a.mkv") }
            val file = fs.getPath("/movies/a.mkv")
            file.writeText("another film")
            file.setLastModifiedTime(FileTime.fromMillis(1000))
            hasPreviews(id) shouldBe false
            runScheduler { awaitGenerated("a.mkv", "a.mkv") }
            store.file(id).readText() shouldBe "pictures of another film"
        }

        test("finished videos are only read again when a scan finds another version") {
            val id = addVideo("a.mkv")
            val file = fs.getPath("/movies/a.mkv")

            fun saveVersion() {
                val (size, time) = file.fileVersion().split("-")
                db.execute("UPDATE media_link SET size_bytes = ?, modified_at = ?", size.toLong(), time.toLong())
            }
            saveVersion()
            runScheduler { awaitGenerated("a.mkv") }
            file.writeText("another film")
            runScheduler { awaitGenerated("a.mkv") }
            saveVersion()
            runScheduler { awaitGenerated("a.mkv", "a.mkv") }
            hasPreviews(id) shouldBe true
        }

        test("a failed video is only tried again when it changed or a user asks for it") {
            val id = addVideo("broken.mkv")
            addVideo("good.mkv", age = 1)
            onGenerate = { name, _ -> if (name == "broken.mkv") throw PreviewException("broken") }
            runScheduler { awaitGenerated("broken.mkv", "good.mkv") }
            hasPreviews(id) shouldBe false
            runScheduler { scheduler ->
                awaitGenerated("broken.mkv", "good.mkv")
                onGenerate = { _, _ -> }
                scheduler.request(id)
                awaitGenerated("broken.mkv", "good.mkv", "broken.mkv")
            }
            hasPreviews(id) shouldBe true
        }

        test("a failure removes the pictures of the previous file") {
            val id = addVideo("a.mkv")
            runScheduler { awaitGenerated("a.mkv") }
            fs.getPath("/movies/a.mkv").writeText("something broken")
            onGenerate = { _, _ -> throw PreviewException("broken") }
            runScheduler { awaitGenerated("a.mkv", "a.mkv") }
            store.file(id).exists() shouldBe false
        }

        test("other problems and files that change meanwhile are no failures of the video") {
            val id = addVideo("a.mkv")
            onGenerate = { _, _ -> throw IOException("disk full") }
            runScheduler { awaitGenerated("a.mkv") }
            onGenerate = { _, _ -> fs.getPath("/movies/a.mkv").writeText("still copied") }
            runScheduler { awaitGenerated("a.mkv", "a.mkv") }
            hasPreviews(id) shouldBe false
            onGenerate = { _, _ ->
                fs.getPath("/movies/a.mkv").deleteExisting()
                throw PreviewException("disconnected")
            }
            runScheduler { awaitGenerated("a.mkv", "a.mkv", "a.mkv") }
            fs.getPath("/movies/a.mkv").writeText("still copied")
            onGenerate = { _, _ -> }
            runScheduler { awaitGenerated("a.mkv", "a.mkv", "a.mkv", "a.mkv") }
            hasPreviews(id) shouldBe true

            hasFfmpeg = false
            addVideo("b.mkv")
            generated.clear()
            runScheduler { awaitGenerated() }
        }

        test("a video whose ffmpeg was ended waits for the next start, others continue") {
            val id = addVideo("a.mkv")
            val other = addVideo("b.mkv", age = 1)
            onGenerate = { name, _ -> if (name == "a.mkv") throw PreviewInterruptedException("killed") }
            runScheduler {
                awaitGenerated("a.mkv", "b.mkv")
                hasPreviews(other) shouldBe true
                lifecycle.emit(LifecycleEvent.Enriched(id))
                awaitGenerated("a.mkv", "b.mkv")
                // Another file can be fine.
                fs.getPath("/movies/a.mkv").writeText("another film")
                lifecycle.emit(LifecycleEvent.Enriched(id))
                awaitGenerated("a.mkv", "b.mkv", "a.mkv")
            }
            onGenerate = { _, _ -> }
            runScheduler { awaitGenerated("a.mkv", "b.mkv", "a.mkv", "a.mkv") }
            hasPreviews(id) shouldBe true
        }

        test("new videos and requests come before the remaining ones") {
            addVideo("1.mkv", age = 1)
            addVideo("2.mkv", age = 2)
            val requested = addVideo("3.mkv", age = 3)
            val isStarted = CompletableDeferred<Unit>()
            val canContinue = CompletableDeferred<Unit>()
            onGenerate = { _, _ ->
                isStarted.complete(Unit)
                canContinue.await()
            }
            runScheduler { scheduler ->
                isStarted.await()
                // The state is only ready after the event.
                lifecycle.emit(LifecycleEvent.Enriched(addVideo("new.mkv", state = LifecycleState.ENRICHED)))
                repeat(3) { scheduler.request(requested) }
                scheduler.request(MediaLinkId("missing"))
                canContinue.complete(Unit)
                awaitGenerated("1.mkv", "3.mkv", "new.mkv", "2.mkv")
            }
        }

        test("several videos are processed at the same time, and a slow one doesn't keep the others from their turn") {
            repeat(6) { addVideo("$it.mkv", age = it) }
            val running = AtomicInteger()
            val most = AtomicInteger()
            val canContinue = CompletableDeferred<Unit>()
            onGenerate = { name, _ ->
                most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                if (name == "0.mkv") canContinue.await() else delay(20.milliseconds)
                running.decrementAndGet()
            }
            runScheduler(maxFiles = 3) { scheduler ->
                eventually(5.seconds) { generated.size shouldBe 6 }
                // It isn't created twice, and not deleted meanwhile.
                scheduler.request(MediaLinkId("0.mkv"))
                mediaLinkDao.deleteById(MediaLinkId("0.mkv"))
                removedLinks.emit(MediaLinkId("0.mkv"))
                lifecycle.emit(LifecycleEvent.Enriched(addVideo("new.mkv")))
                eventually(5.seconds) { generated.last() shouldBe "new.mkv" }
                store.file(MediaLinkId("0.mkv")).parent.exists() shouldBe true
                generated.size shouldBe 7
                canContinue.complete(Unit)
                eventually(5.seconds) { store.file(MediaLinkId("0.mkv")).parent.exists() shouldBe false }
            }
            most.get() shouldBe 3
        }

        test("a video that fails for another reason doesn't stop the others, unless all of them fail") {
            repeat(6) { addVideo("$it.mkv", age = it) }
            onGenerate = { name, _ -> if (name == "0.mkv") throw IOException("disk error") }
            runScheduler { awaitGenerated(*Array(6) { "$it.mkv" }) }

            generated.clear()
            repeat(6) { fs.getPath("/movies/$it.mkv").writeText("another film") }
            onGenerate = { _, _ -> throw IOException("disk full") }
            runScheduler { awaitGenerated("0.mkv", "1.mkv", "2.mkv") }
        }

        test("new videos are noticed while nothing is left to do") {
            runScheduler {
                awaitGenerated()
                lifecycle.emit(LifecycleEvent.Enriched(addVideo("new.mkv")))
                awaitGenerated("new.mkv")
            }
        }

        test("players that need the processor come first") {
            addVideo("a.mkv")
            isEncoding = true
            runScheduler {
                awaitGenerated()
                isEncoding = false
                awaitGenerated("a.mkv")
            }
        }

        test("only requested videos are processed when it is turned off") {
            db
                .update(SETTING)
                .set(SETTING.VALUE, "false")
                .where(SETTING.KEY.eq("previews.enabled"))
                .execute() shouldBe 1
            val id = addVideo("a.mkv")
            addVideo("b.mkv")
            runScheduler { scheduler ->
                awaitGenerated()
                scheduler.request(id)
                awaitGenerated("a.mkv")
            }
        }

        test("all pictures are deleted, and stay away when they are turned off") {
            val id = addVideo("a.mkv")
            runScheduler { scheduler ->
                awaitGenerated("a.mkv")
                eventually(5.seconds) { store.findSizes() shouldBe listOf("pictures of a.mkv".length.toLong()) }
                db
                    .update(SETTING)
                    .set(SETTING.VALUE, "false")
                    .where(SETTING.KEY.eq("previews.enabled"))
                    .execute()
                scheduler.deleteAll()
                eventually(5.seconds) { store.findIds().isEmpty() shouldBe true }
                awaitGenerated("a.mkv")
                hasPreviews(id) shouldBe false
            }
        }

        test("the pictures of a removed video are deleted, also when they were just created") {
            val old = addVideo("aa-old.mkv", age = 1)
            val other = addVideo("bb-old.mkv", age = 2)
            runScheduler { awaitGenerated("aa-old.mkv", "bb-old.mkv") }
            val new = addVideo("new.mkv")
            val isStarted = CompletableDeferred<Unit>()
            val canContinue = CompletableDeferred<Unit>()
            onGenerate = { _, _ ->
                isStarted.complete(Unit)
                canContinue.await()
            }
            runScheduler {
                isStarted.await()
                listOf(new, old).forEach {
                    mediaLinkDao.deleteById(it)
                    removedLinks.emit(it)
                }
                canContinue.complete(Unit)
                eventually(5.seconds) { listOf(new, old).none { store.file(it).parent.exists() } shouldBe true }
                store.file(other).exists() shouldBe true
            }
        }

        test("the pictures of a video that was removed before the server stopped are deleted at the next start") {
            val removed = addVideo("removed.mkv")
            val other = addVideo("other.mkv", age = 1)
            runScheduler { awaitGenerated("removed.mkv", "other.mkv") }
            mediaLinkDao.deleteById(removed)
            runScheduler {
                eventually(5.seconds) { store.file(removed).parent.exists() shouldBe false }
                hasPreviews(other) shouldBe true
            }
        }

        test("only a folder of a video can be deleted") {
            val id = addVideo("a.mkv")
            runScheduler { awaitGenerated("a.mkv") }
            val outside = fs.getPath("/data/other/index-sd.bif").apply { parent.createDirectories() }
            outside.writeText("something else")
            listOf(
                "",
                ".",
                "..",
                "kv",
                "../kv",
                "a.mkv/..",
                "../../other",
                "/data/other",
                "missing",
            ).forEach { store.delete(MediaLinkId(it)) }
            hasPreviews(id) shouldBe true
            outside.exists() shouldBe true
        }

        test("a cancelled video is no failure") {
            val id = addVideo("a.mkv")
            val isStarted = CompletableDeferred<Unit>()
            onGenerate = { _, _ ->
                isStarted.complete(Unit)
                awaitCancellation()
            }
            runScheduler { isStarted.await() }
            store.isProcessed(id, fs.getPath("/movies/a.mkv").fileVersion()) shouldBe false
        }

        test("failures are known until the video works or changes, and can be tried once more") {
            val id = addVideo("broken.mkv")
            addVideo("good.mkv", age = 1)
            onGenerate = { name, _ -> if (name == "broken.mkv") throw PreviewException("no video") }
            runScheduler { scheduler ->
                awaitGenerated("broken.mkv", "good.mkv")
                scheduler.state.value.run { succeeded to failed } shouldBe (1 to 1)
                failures.find(ActivityKind.PREVIEWS).single().run {
                    mediaLinkId shouldBe id
                    message shouldBe "no video"
                }
                scheduler.retry(listOf(id))
                awaitGenerated("broken.mkv", "good.mkv", "broken.mkv")
                onGenerate = { _, _ -> }
                scheduler.retry(listOf(id))
                awaitGenerated("broken.mkv", "good.mkv", "broken.mkv", "broken.mkv")
                failures.find(ActivityKind.PREVIEWS).isEmpty() shouldBe true
                hasPreviews(id) shouldBe true
            }
        }

        test("only what is missing counts as left") {
            repeat(3) { addVideo("old $it.mkv", age = it) }
            runScheduler { awaitGenerated("old 0.mkv", "old 1.mkv", "old 2.mkv") }
            repeat(2) { addVideo("new $it.mkv") }
            val canContinue = CompletableDeferred<Unit>()
            onGenerate = { _, _ -> canContinue.await() }
            runScheduler { scheduler ->
                eventually(5.seconds) { scheduler.state.value.run { total to current.size } shouldBe (2 to 1) }
                canContinue.complete(Unit)
                eventually(5.seconds) { scheduler.state.value.startedAt shouldBe null }
                scheduler.state.value.succeeded shouldBe 2
            }
        }

        test("a pause lets the current video finish, and only requested ones start") {
            repeat(3) { addVideo("$it.mkv", age = it) }
            val isStarted = CompletableDeferred<Unit>()
            val canContinue = CompletableDeferred<Unit>()
            onGenerate = { _, _ ->
                isStarted.complete(Unit)
                canContinue.await()
            }
            runScheduler { scheduler ->
                isStarted.await()
                pause.set(ActivityPauseRequest(isPaused = true))
                canContinue.complete(Unit)
                awaitGenerated("0.mkv")
                hasPreviews(MediaLinkId("0.mkv")) shouldBe true
                scheduler.state.value.waiting shouldBe ActivityWaitingReason.PAUSED
                scheduler.request(MediaLinkId("2.mkv"))
                awaitGenerated("0.mkv", "2.mkv")
                pause.set(ActivityPauseRequest(isPaused = false))
                awaitGenerated("0.mkv", "2.mkv", "1.mkv")
            }
        }
    })
