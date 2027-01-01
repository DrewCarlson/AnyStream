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

import anystream.db.DownloadConversionDao
import anystream.db.MediaLinkDao
import anystream.db.PreparedVersionDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.media.scanner.MediaFileScanner
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.VideoQuality
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.DownloadConversion.State
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.downloads.DownloadConversionFiles
import anystream.service.stream.downloads.DownloadRemuxer
import anystream.service.stream.fileVersion
import anystream.service.stream.prepared.Conversion
import anystream.service.stream.prepared.PreparedVersionEncoder
import anystream.service.stream.prepared.PreparedVersionException
import anystream.service.stream.prepared.PreparedVersionFiles
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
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
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val GB = 1_000_000_000L

class DownloadConversionsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ DownloadConversionDao(db) })
        val files by bindForTest({ DownloadConversionFiles(fs.getPath("/data")) })
        val preparedDao by bindForTest({ PreparedVersionDao(db) })
        val preparedFiles by bindForTest({ PreparedVersionFiles(fs.getPath("/data")) })
        val quality = VideoQuality(720, 3_000_000)

        /** The video is copied for this one, so it needs little space. */
        val smallQuality = VideoQuality(480, 1_500_000)
        val converted = CopyOnWriteArrayList<Path>()
        var user = UserId("")
        var isEncoding = false
        var neededBytes = GB

        /** Whether the video can be copied. */
        var isCommon = false

        /** What happens instead of running ffmpeg. */
        var onConvert: suspend (isPaused: StateFlow<Boolean>) -> Unit = {}
        var onPlan: suspend () -> Unit = {}
        val conversion = mockk<Conversion> { every { maxBytes } answers { neededBytes } }
        val encoder = mockk<PreparedVersionEncoder> {
            coEvery { isAvailable() } returns true
            coEvery { plan(any(), any()) } coAnswers {
                onPlan()
                conversion.takeUnless { isCommon || secondArg<VideoQuality>() == smallQuality }
            }
            coEvery { convert(any(), any(), any(), any()) } coAnswers {
                converted.add(secondArg<Path>())
                onConvert(thirdArg())
                secondArg<Path>().writeText("converted")
            }
        }
        val remuxer = mockk<DownloadRemuxer> {
            coEvery { remux(any(), any(), any()) } answers { secondArg<Path>().writeText("copied") }
        }
        val manager = mockk<TranscodeSessionManager> { every { isEncodingVideo } answers { isEncoding } }
        val scanner = mockk<MediaFileScanner> { every { removedLinks } returns MutableSharedFlow() }

        beforeTest {
            converted.clear()
            isEncoding = false
            isCommon = false
            neededBytes = GB
            onConvert = {}
            onPlan = {}
            user = library.addUser("user")
            fs.getPath("/media").createDirectories()
        }

        suspend fun addVideo(name: String): MediaLinkId {
            val id = MediaLinkDao(db).findByMetadataId(library.addMovie(name), ContentAccess.All).single().id
            fs.getPath("/media/$id").writeText(name)
            return id
        }

        fun versionOf(id: MediaLinkId) = fs.getPath("/media/$id").fileVersion()

        val pause by bindForTest({ createPause(db) })
        val work by bindForTest({ BackgroundWork(manager, pause) })

        suspend fun runConversions(block: suspend (DownloadConversions) -> Unit) =
            coroutineScope {
                val conversions = DownloadConversions(
                    dao,
                    encoder,
                    remuxer,
                    files,
                    preparedDao,
                    preparedFiles,
                    SettingsDao(db),
                    work,
                    scanner,
                    fs,
                ).apply { pollInterval = 10.milliseconds }
                val job = launch(Dispatchers.IO) { conversions.run() }
                try {
                    block(conversions)
                } finally {
                    job.cancelAndJoin()
                }
            }

        suspend fun DownloadConversions.awaitState(
            order: String,
            state: State,
        ) = eventually(5.seconds) {
            val found = find(user, order).shouldNotBeNull()
            describe(found).also { it.state shouldBe state }
        }

        test("a file is converted once, and deleted when the device has it") {
            val video = addVideo("movie")
            runConversions { conversions ->
                val order = conversions.order(user, "order", video, versionOf(video), quality).shouldNotBeNull()
                conversions.awaitState("order", State.READY).size shouldBe "converted".length
                conversions.order(user, "order", video, versionOf(video), quality)?.id shouldBe order.id
                converted.size shouldBe 1
                conversions.findFile(order.id, user, video)?.path?.readText() shouldBe "converted"
                conversions.findFile(order.id, UserId("other"), video) shouldBe null
                conversions.findFile(order.id, user, MediaLinkId("other")) shouldBe null

                conversions.delete(user, "order") shouldBe true
                eventually(5.seconds) { files.findAll() shouldBe emptyMap() }
            }
        }

        test("an order in another quality replaces the one before") {
            val video = addVideo("movie")
            runConversions { conversions ->
                val first = conversions.order(user, "order", video, versionOf(video), quality).shouldNotBeNull()
                conversions.awaitState("order", State.READY)
                val lower = quality.copy(height = 360)
                val second = conversions.order(user, "order", video, versionOf(video), lower).shouldNotBeNull()
                second.id shouldNotBe first.id
                second.quality shouldBe lower
                conversions.awaitState("order", State.READY)
                conversions.order(user, "order", video, versionOf(video), lower)?.id shouldBe second.id
                eventually(5.seconds) { files.findAll().keys shouldBe setOf(second.id) }
            }
        }

        test("video that every device plays is copied") {
            val video = addVideo("movie")
            isCommon = true
            runConversions { conversions ->
                conversions.order(user, "order", video, versionOf(video), quality)
                conversions.awaitState("order", State.READY).size shouldBe "copied".length
            }
            converted.size shouldBe 0
        }

        test("a version that was prepared in the same quality is copied, unless it is larger than the download may be") {
            val video = addVideo("movie")
            preparedDao.order(listOf(video), quality)
            val prepared = preparedDao.findNext(0).shouldNotBeNull().id
            preparedFiles.prepareWork()
            preparedFiles.find(prepared).writeText("prepared")
            preparedDao.markReady(prepared, versionOf(video), 8)
            runConversions { conversions ->
                val order = conversions.order(user, "order", video, versionOf(video), quality).shouldNotBeNull()
                conversions.awaitState("order", State.READY)
                files.find(order.id).readText() shouldBe "prepared"
                converted.size shouldBe 0
                conversions.delete(user, "order")
                eventually(5.seconds) { files.findAll() shouldBe emptyMap() }
                preparedFiles.find(prepared).exists() shouldBe true

                conversions.order(user, "better", video, versionOf(video), quality.copy(height = 1080))
                conversions.awaitState("better", State.READY)
                converted.size shouldBe 1
                neededBytes = 5
                conversions.order(user, "limited", video, versionOf(video), quality)
                conversions.awaitState("limited", State.READY)
                converted.size shouldBe 2
            }
        }

        test("a conversion that the server interrupted starts again, and leaves no parts behind") {
            val video = addVideo("movie")
            val isStarted = CompletableDeferred<Unit>()
            onConvert = {
                isStarted.complete(Unit)
                awaitCancellation()
            }
            runConversions { conversions ->
                conversions.order(user, "order", video, versionOf(video), quality)
                isStarted.await()
                work.isConvertingDownload shouldBe true
                conversions.awaitState("order", State.RUNNING)
            }
            work.isConvertingDownload shouldBe false
            fs.getPath("/data/downloads/work").exists() shouldBe false
            onConvert = {}
            runConversions { it.awaitState("order", State.READY) }
        }

        test("streams come first") {
            val video = addVideo("movie")
            isEncoding = true
            onConvert = { isPaused ->
                isEncoding = true
                isPaused.first { it }
                isEncoding = false
                isPaused.first { !it }
            }
            runConversions { conversions ->
                conversions.order(user, "order", video, versionOf(video), quality)
                eventually(5.seconds) { conversions.awaitState("order", State.RUNNING).problem.shouldNotBeNull() }
                converted.size shouldBe 0
                isEncoding = false
                conversions.awaitState("order", State.READY)
            }
        }

        test("files that weren't downloaded yet never use more than the allowed space") {
            db.execute("UPDATE setting SET value = '2' WHERE key = 'downloads.max_gb'") shouldBe 1
            val video = addVideo("movie")
            neededBytes = 3 * GB
            runConversions { conversions ->
                pause.set(ActivityPauseRequest(isPaused = true))
                conversions.order(user, "large", video, versionOf(video), quality)
                conversions.awaitState("large", State.FAILED)

                neededBytes = 2 * GB
                conversions.order(user, "first", video, versionOf(video), quality)
                conversions.awaitState("first", State.READY)
                conversions.order(user, "second", video, versionOf(video), quality)
                eventually(5.seconds) {
                    conversions.awaitState("second", State.QUEUED).problem shouldBe "Waiting for free space on the server"
                    conversions.state.value.waiting shouldBe ActivityWaitingReason.DISK_FULL
                }
                conversions.state.value.run { checkNotNull(total) - done } shouldBe 1
                // Another one that fits doesn't have to wait for it.
                conversions.order(user, "small", video, versionOf(video), smallQuality)
                conversions.awaitState("small", State.READY)
                conversions.awaitState("second", State.QUEUED)
                conversions.delete(user, "small")
                conversions.delete(user, "first")
                conversions.awaitState("second", State.READY)
                eventually(5.seconds) { conversions.state.value.startedAt shouldBe null }
                conversions.state.value.run { succeeded to failed } shouldBe (3 to 1)
            }
        }

        test("a download that lacks space waits until there is enough or its original is missing") {
            db.execute("UPDATE setting SET value = '2' WHERE key = 'downloads.max_gb'") shouldBe 1
            val video = addVideo("movie")
            neededBytes = 2 * GB
            runConversions { conversions ->
                conversions.order(user, "first", video, versionOf(video), quality)
                conversions.awaitState("first", State.READY)
                conversions.order(user, "second", video, versionOf(video), quality)
                eventually(5.seconds) { conversions.state.value.waiting shouldBe ActivityWaitingReason.DISK_FULL }

                val isChecking = CompletableDeferred<Unit>()
                val canContinue = CompletableDeferred<Unit>()
                onPlan = {
                    isChecking.complete(Unit)
                    canContinue.await()
                }
                conversions.wakeUp()
                isChecking.await()
                conversions.state.value.run { waiting to current } shouldBe (ActivityWaitingReason.DISK_FULL to emptyList<String>())
                canContinue.complete(Unit)

                MediaLinkDao(db).markMissing(listOf("/media/$video"), now = 1)
                eventually(5.seconds) {
                    // Cleans up.
                    conversions.delete(user, "unknown")
                    conversions.state.value.startedAt shouldBe null
                }
                dao.find(user, "second").shouldNotBeNull()
            }
        }

        test("a cancelled order makes room for the next one") {
            val video = addVideo("movie")
            val isStarted = CompletableDeferred<Unit>()
            onConvert = { if (isStarted.complete(Unit)) awaitCancellation() }
            runConversions { conversions ->
                conversions.order(user, "first", video, versionOf(video), quality)
                isStarted.await()
                conversions.order(user, "second", video, versionOf(video), quality)
                conversions.delete(user, "first")
                conversions.awaitState("second", State.READY)
                files.findAll().size shouldBe 1
            }
        }

        test("broken and replaced files fail, and can be ordered again") {
            val video = addVideo("movie")
            onConvert = { throw PreparedVersionException("Error in /media/$video") }
            runConversions { conversions ->
                val first = conversions.order(user, "order", video, versionOf(video), quality).shouldNotBeNull()
                conversions.awaitState("order", State.FAILED).problem shouldBe "Error in $video"
                onConvert = {}
                (conversions.order(user, "order", video, versionOf(video), quality).shouldNotBeNull().id > first.id) shouldBe true
                conversions.awaitState("order", State.READY)

                conversions.order(user, "old", video, "1-1", quality)
                conversions.awaitState("old", State.FAILED)
            }
        }

        test("unused orders and those whose file is gone are forgotten") {
            val video = addVideo("movie")
            val old = dao.insert(user, "old", video, versionOf(video), quality, Clock.System.now() - 8.days)
            files.prepareWork()
            files.find(old.id).writeText("converted")
            dao.markReady(old.id, 9)
            runConversions { conversions ->
                eventually(5.seconds) { files.findAll() shouldBe emptyMap() }
                val order = conversions.order(user, "order", video, versionOf(video), quality).shouldNotBeNull()
                conversions.awaitState("order", State.READY)
                files.find(order.id).deleteExisting()
                conversions.delete(user, "unknown")
                eventually(5.seconds) { dao.find(order.id) shouldBe null }
            }
        }

        test("the queue of a user is limited") {
            val video = addVideo("movie")
            isEncoding = true
            runConversions { conversions ->
                repeat(50) { conversions.order(user, "$it", video, versionOf(video), quality).shouldNotBeNull() }
                conversions.order(user, "last", video, versionOf(video), quality) shouldBe null
            }
        }
    })
