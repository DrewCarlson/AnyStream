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

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.PreparedVersionDao
import anystream.db.SettingsDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.media.scanner.MediaFileScanner
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityWaitingReason
import anystream.service.stream.StreamService
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.fileVersion
import anystream.service.stream.prepared.Conversion
import anystream.service.stream.prepared.PreparedVersionEncoder
import anystream.service.stream.prepared.PreparedVersionException
import anystream.service.stream.prepared.PreparedVersionFiles
import io.kotest.assertions.nondeterministic.continually
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.file.Path
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val GB = 1_000_000_000L

class PreparedVersionSchedulerTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val dao by bindForTest({ PreparedVersionDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val files by bindForTest({ PreparedVersionFiles(fs.getPath("/data")) })
        val quality = VideoQuality(720, 3_000_000)
        val removedLinks = MutableSharedFlow<MediaLinkId>()
        val scanner = mockk<MediaFileScanner> { every { this@mockk.removedLinks } returns removedLinks }
        val converted = CopyOnWriteArrayList<String>()
        val playing = CopyOnWriteArrayList<Path>()
        var directory = DirectoryId("")
        var neededBytes = 0L

        /** Of those that need another size than the others. */
        val sizes = mutableMapOf<String, Long>()
        var isEncoding = false
        var hour = 12

        /** What happens instead of running ffmpeg. */
        var onConvert: suspend (name: String, isPaused: StateFlow<Boolean>) -> Unit = { _, _ -> }
        val names = mutableMapOf<Conversion, String>()

        fun createConversion(name: String): Conversion? {
            if (name.startsWith("unneeded")) return null
            val conversion = mockk<Conversion> { every { maxBytes } returns (sizes[name] ?: neededBytes) }
            names[conversion] = name
            return conversion
        }
        val encoder = mockk<PreparedVersionEncoder> {
            coEvery { isAvailable() } returns true
            coEvery { plan(any(), any()) } answers { createConversion(firstArg<Path>().name) }
            coEvery { convert(any(), any(), any(), any()) } coAnswers {
                val name = names.getValue(firstArg())
                converted += name
                onConvert(name, thirdArg())
                secondArg<Path>().writeText("converted $name")
            }
        }
        val manager = mockk<TranscodeSessionManager> { every { isEncodingVideo } answers { isEncoding } }
        val streamService = mockk<StreamService> { every { isPlayingPrepared(any()) } answers { firstArg<Path>() in playing } }

        beforeTest {
            converted.clear()
            playing.clear()
            names.clear()
            sizes.clear()
            isEncoding = false
            hour = 12
            neededBytes = GB
            onConvert = { _, _ -> }
            fs.getPath("/movies").createDirectories()
            val libraryDao = LibraryDao(db)
            directory = libraryDao.insertDirectory(null, libraryDao.insertLibrary(MediaKind.MOVIE).id, "/movies").id
        }

        suspend fun addVideo(name: String): MediaLinkId {
            val file = fs.getPath("/movies/$name").apply { writeText(name) }
            val now = Clock.System.now()
            mediaLinkDao.insertLink(
                MediaLink(
                    id = MediaLinkId(name),
                    directoryId = directory,
                    filePath = "$file",
                    descriptor = Descriptor.VIDEO,
                    mediaKind = MediaKind.MOVIE,
                    type = MediaLinkType.LOCAL,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            return MediaLinkId(name)
        }

        /** What a scan of the library does. */
        fun markScanned(name: String) {
            val file = fs.getPath("/movies/$name")
            db.execute(
                "UPDATE media_link SET size_bytes = ?, modified_at = ? WHERE id = ?",
                file.fileSize(),
                file.getLastModifiedTime().toMillis(),
                name,
            )
        }

        fun setSetting(
            key: String,
            value: Int,
        ) = db.execute("UPDATE setting SET value = ? WHERE key = ?", "$value", "prepared.$key") shouldBe 1

        suspend fun states() = dao.find(null, null, 0, 100).associate { it.title to it.state }

        suspend fun idOf(name: String) = dao.find(null, null, 0, 100).first { it.title == name }.id

        suspend fun isReady(name: String) =
            dao.findReady(MediaLinkId(name), fs.getPath("/movies/$name").fileVersion()).keys.any { files.find(it).exists() }

        val pause by bindForTest({ createPause(db) })
        val work by bindForTest({ BackgroundWork(manager, pause) })

        suspend fun runScheduler(block: suspend (PreparedVersionScheduler) -> Unit) =
            coroutineScope {
                val scheduler = PreparedVersionScheduler(
                    dao,
                    encoder,
                    files,
                    SettingsDao(db),
                    work,
                    streamService,
                    scanner,
                    fs,
                ).apply {
                    pollInterval = 10.milliseconds
                    currentHour = { hour }
                }
                val job = launch(Dispatchers.IO) { scheduler.run() }
                try {
                    block(scheduler)
                } finally {
                    job.cancelAndJoin()
                }
            }

        test("versions are converted one after the other and stored outside of the library") {
            val ids = listOf("b.mkv", "a.mkv", "unneeded.mp4").map { addVideo(it) }
            var running = 0
            onConvert = { _, _ ->
                (++running) shouldBe 1
                running--
            }
            runScheduler { scheduler ->
                scheduler.order(ids, quality) shouldBe 3
                eventually(5.seconds) { dao.countByState()[PreparedVersionState.QUEUED] shouldBe null }
                scheduler.progress shouldBe null
                scheduler.waitingFor shouldBe null
            }
            converted.shouldContainExactly("b.mkv", "a.mkv")
            states()["unneeded.mp4"] shouldBe PreparedVersionState.UNNEEDED
            files.find(idOf("a.mkv")).readText() shouldBe "converted a.mkv"
            isReady("a.mkv") shouldBe true
            dao.fetchUsedBytes() shouldBe listOf("a.mkv", "b.mkv").sumOf { files.find(idOf(it)).fileSize() }
            fs.getPath("/movies").listDirectoryEntries().size shouldBe 3
            files.findAll().size shouldBe 2
        }

        test("a conversion that the server interrupted starts again") {
            dao.order(listOf(addVideo("a.mkv")), quality)
            val isStarted = CompletableDeferred<Unit>()
            onConvert = { _, _ ->
                isStarted.complete(Unit)
                awaitCancellation()
            }
            runScheduler { scheduler ->
                isStarted.await()
                scheduler.progress?.id shouldBe idOf("a.mkv")
            }
            states()["a.mkv"] shouldBe PreparedVersionState.QUEUED
            onConvert = { _, _ -> }
            runScheduler { eventually(5.seconds) { isReady("a.mkv") shouldBe true } }
        }

        test("nothing is converted while a stream needs the processor or outside of the hours") {
            dao.order(listOf(addVideo("a.mkv")), quality)
            isEncoding = true
            setSetting("start_hour", 22)
            setSetting("end_hour", 6)
            runScheduler { scheduler ->
                eventually(5.seconds) { scheduler.waitingFor.shouldNotBeNull() shouldContain "Waiting for a stream" }
                isEncoding = false
                eventually(5.seconds) { scheduler.waitingFor shouldBe "Waiting until 22:00." }
                converted.shouldBeEmpty()
                hour = 3
                eventually(5.seconds) { isReady("a.mkv") shouldBe true }
            }
        }

        test("downloads are converted first") {
            dao.order(listOf(addVideo("a.mkv")), quality)
            work.isConvertingDownload = true
            runScheduler { scheduler ->
                eventually(5.seconds) { scheduler.waitingFor shouldBe "Waiting for a download to finish transcoding." }
                converted.shouldBeEmpty()
                work.isConvertingDownload = false
                eventually(5.seconds) { isReady("a.mkv") shouldBe true }
            }
        }

        test("a running conversion is paused for a stream") {
            dao.order(listOf(addVideo("a.mkv")), quality)
            val isPausedOnce = CompletableDeferred<Unit>()
            onConvert = { _, isPaused ->
                isEncoding = true
                isPaused.first { it }
                isPausedOnce.complete(Unit)
                isPaused.first { !it }
            }
            runScheduler { scheduler ->
                isPausedOnce.await()
                scheduler.waitingFor.shouldNotBeNull()
                continually(100.milliseconds) { isReady("a.mkv") shouldBe false }
                isEncoding = false
                eventually(5.seconds) { isReady("a.mkv") shouldBe true }
            }
        }

        test("versions never use more than the allowed space") {
            setSetting("max_gb", 2)
            val (large, first, second) = listOf("large.mkv", "first.mkv", "second.mkv").map { addVideo(it) }
            neededBytes = 3 * GB
            runScheduler { scheduler ->
                scheduler.order(listOf(large), quality)
                eventually(5.seconds) { states()["large.mkv"] shouldBe PreparedVersionState.FAILED }
                converted.shouldBeEmpty()

                neededBytes = 2 * GB
                scheduler.order(listOf(first), quality)
                eventually(5.seconds) { isReady("first.mkv") shouldBe true }
                scheduler.order(listOf(second), quality)
                eventually(5.seconds) { scheduler.waitingFor.shouldNotBeNull() shouldContain "storage limit" }
                scheduler.delete(idOf("first.mkv")) shouldBe true
                eventually(5.seconds) { isReady("second.mkv") shouldBe true }
            }
        }

        test("a version that lacks space doesn't keep smaller ones from their turn") {
            setSetting("max_gb", 3)
            sizes["large.mkv"] = 3 * GB
            val (first, large, small) = listOf("first.mkv", "large.mkv", "small.mkv").map { addVideo(it) }
            runScheduler { scheduler ->
                scheduler.order(listOf(first), quality)
                eventually(5.seconds) { isReady("first.mkv") shouldBe true }
                scheduler.order(listOf(large, small), quality)
                eventually(5.seconds) { isReady("small.mkv") shouldBe true }
                eventually(5.seconds) {
                    scheduler.waitingFor.shouldNotBeNull() shouldContain "storage limit"
                    scheduler.state.value.waiting shouldBe ActivityWaitingReason.DISK_FULL
                    scheduler.state.value.run { checkNotNull(total) - done } shouldBe 1
                }
                states()["large.mkv"] shouldBe PreparedVersionState.QUEUED

                setSetting("max_gb", 2)
                scheduler.wakeUp()
                eventually(5.seconds) {
                    states()["large.mkv"] shouldBe PreparedVersionState.FAILED
                    scheduler.waitingFor shouldBe null
                }
                // Its size is known since the first attempt.
                names.values.count { it == "large.mkv" } shouldBe 1
            }
        }

        test("a cancelled or deleted version leaves nothing behind") {
            val ids = listOf("a.mkv", "b.mkv").map { addVideo(it) }
            val isStarted = CompletableDeferred<Unit>()
            onConvert = { name, _ ->
                if (name == "a.mkv") {
                    isStarted.complete(Unit)
                    awaitCancellation()
                }
            }
            runScheduler { scheduler ->
                scheduler.order(ids, quality)
                isStarted.await()
                scheduler.delete(idOf("a.mkv")) shouldBe true
                eventually(5.seconds) { isReady("b.mkv") shouldBe true }
                states().keys shouldBe setOf("b.mkv")

                val id = idOf("b.mkv")
                playing.add(files.find(id))
                scheduler.delete(id) shouldBe true
                scheduler.delete(id) shouldBe false
                continually(200.milliseconds) { files.find(id).exists() shouldBe true }
                playing.clear()
                scheduler.deleteAll(PreparedVersionState.READY)
                eventually(5.seconds) { files.findAll() shouldBe emptyMap() }
            }
        }

        test("converting ends when the original is removed from the library") {
            val ids = listOf("a.mkv", "b.mkv").map { addVideo(it) }
            val isStarted = CompletableDeferred<Unit>()
            onConvert = { name, _ ->
                if (name == "a.mkv") {
                    isStarted.complete(Unit)
                    awaitCancellation()
                }
            }
            runScheduler { scheduler ->
                scheduler.order(ids, quality)
                isStarted.await()
                mediaLinkDao.deleteById(ids.first())
                removedLinks.emit(ids.first())
                eventually(5.seconds) { isReady("b.mkv") shouldBe true }
            }
        }

        test("a video that can't be converted fails, other problems are tried again") {
            val ids = listOf("broken.mkv", "gone.mkv", "full.mkv", "good.mkv").map { addVideo(it) }
            onConvert = { name, _ ->
                when (name) {
                    "broken.mkv" -> {
                        throw PreparedVersionException("broken")
                    }

                    "gone.mkv" -> {
                        fs.getPath("/movies/gone.mkv").deleteExisting()
                        throw PreparedVersionException("No such file")
                    }

                    "full.mkv" -> {
                        throw IOException("disk full")
                    }
                }
            }
            runScheduler { scheduler ->
                scheduler.order(ids, quality)
                eventually(5.seconds) { isReady("good.mkv") shouldBe true }
                states() shouldBe mapOf(
                    "broken.mkv" to PreparedVersionState.FAILED,
                    "gone.mkv" to PreparedVersionState.QUEUED,
                    "full.mkv" to PreparedVersionState.QUEUED,
                    "good.mkv" to PreparedVersionState.READY,
                )
                onConvert = { _, _ -> }
                scheduler.retry(idOf("broken.mkv")) shouldBe true
                scheduler.retry(0) shouldBe false
                eventually(5.seconds) { listOf("broken.mkv", "full.mkv").all { isReady(it) } shouldBe true }
            }
        }

        test("a replaced original is converted again, and the version of a removed one is deleted") {
            val (replaced, removed) = listOf("replaced.mkv", "removed.mkv").map { addVideo(it) }
            dao.order(listOf(replaced, removed), quality)
            runScheduler { eventually(5.seconds) { listOf("replaced.mkv", "removed.mkv").all { isReady(it) } shouldBe true } }
            val removedFile = files.find(idOf("removed.mkv"))
            files.find(1000).writeText("unknown")

            fs.getPath("/movies/replaced.mkv").writeText("another film")
            isReady("replaced.mkv") shouldBe false
            markScanned("replaced.mkv")
            converted.clear()
            runScheduler {
                eventually(5.seconds) { isReady("replaced.mkv") shouldBe true }
                converted.shouldContainExactly("replaced.mkv")
                files.find(1000).exists() shouldBe false

                mediaLinkDao.deleteById(removed)
                removedLinks.emit(removed)
                eventually(5.seconds) { removedFile.exists() shouldBe false }
                isReady("replaced.mkv") shouldBe true
            }
        }

        test("a version whose file is gone is converted again") {
            dao.order(listOf(addVideo("a.mkv")), quality)
            runScheduler { eventually(5.seconds) { isReady("a.mkv") shouldBe true } }
            files.find(idOf("a.mkv")).deleteExisting()
            runScheduler { eventually(5.seconds) { isReady("a.mkv") shouldBe true } }
            converted.shouldContainExactly("a.mkv", "a.mkv")
        }

        test("hours can include midnight") {
            fun hours(
                start: Int,
                end: Int,
            ) = (0..23).filter { isWithinHours(it, start, end) }
            hours(0, 0) shouldBe (0..23).toList()
            hours(5, 5) shouldBe (0..23).toList()
            hours(1, 4) shouldBe listOf(1, 2, 3)
            hours(22, 2) shouldBe listOf(0, 1, 22, 23)
        }

        test("a pause lets the current conversion finish, and what is left is known") {
            val ids = listOf("a.mkv", "b.mkv", "c.mkv").map { addVideo(it) }
            val isStarted = CompletableDeferred<Unit>()
            val canContinue = CompletableDeferred<Unit>()
            onConvert = { _, _ ->
                isStarted.complete(Unit)
                canContinue.await()
            }
            runScheduler { scheduler ->
                scheduler.order(ids, quality)
                isStarted.await()
                eventually(5.seconds) { scheduler.state.value.run { total to current } shouldBe (3 to listOf("a.mkv")) }
                pause.set(ActivityPauseRequest(isPaused = true))
                canContinue.complete(Unit)
                eventually(5.seconds) { scheduler.state.value.waiting shouldBe ActivityWaitingReason.PAUSED }
                scheduler.state.value.run { done to total } shouldBe (1 to 3)
                continually(100.milliseconds) { converted.size shouldBe 1 }
                scheduler.delete(idOf("c.mkv"))
                scheduler.state.value.total shouldBe 2
                pause.set(ActivityPauseRequest(isPaused = false))
                eventually(5.seconds) { scheduler.state.value.startedAt shouldBe null }
                scheduler.state.value.succeeded shouldBe 2
            }
        }

        test("the next start is today or tomorrow") {
            val noon = ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneOffset.UTC)
            findNextStart(22, noon) shouldBe Instant.parse("2026-06-01T22:00:00Z")
            findNextStart(12, noon) shouldBe Instant.parse("2026-06-02T12:00:00Z")
            findNextStart(2, noon) shouldBe Instant.parse("2026-06-02T02:00:00Z")
        }
    })
