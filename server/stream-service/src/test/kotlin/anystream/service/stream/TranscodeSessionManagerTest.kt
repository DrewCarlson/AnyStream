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
package anystream.service.stream

import anystream.models.MediaLinkId
import anystream.models.PlaybackSessionId
import anystream.models.StreamFormat
import anystream.models.TranscodeSession.State
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class FakeEncoder(
    var autoFinish: Boolean = true,
) : SegmentEncoder {
    val runs = CopyOnWriteArrayList<Run>()
    var failOnStart = false
    var hardware: VideoEncoder? = null
    var failHardwareOnStart = false
    var failEfficientOnStart = false

    /** How often a failure leads to another way of using the hardware. */
    var otherWays = 0
    var efficientEncoders = emptyList<EfficientEncoder>()

    override suspend fun findEfficientEncoders() = efficientEncoders

    /** Whether mp4 segments are real ones. */
    var writesMp4 = false

    inner class Run(
        val job: SegmentJob,
    ) : SegmentProcess {
        private var next = job.startSegment
        private var error: Exception? = null

        @Volatile
        override var isDone = false
            private set

        @Volatile
        var isPaused = false
            private set

        @Volatile
        var isKilled = false
            private set

        /** Whether it takes until [finish] to end after it was killed. */
        @Volatile
        var endsLater = false

        @Volatile
        override var cpuTime: Duration? = null
        override val command = "ffmpeg from ${job.startSegment}"
        override val videoEncoder = hardware?.takeIf { job.allowHardware } ?: VideoEncoder.SOFTWARE

        /** Write segments up to and including [last], leaving the one after it unfinished. */
        fun writeUntil(last: Int) {
            while (next <= minOf(last + 1, job.plan.lastSegment)) {
                val file = job.outputDir.resolve("${job.name}-$next.${job.plan.segmentExtension}")
                if (writesMp4 && job.plan.isFmp4) {
                    job.outputDir.resolve("${job.name}-init.mp4").writeBytes(createMp4Header())
                    file.writeBytes(createMp4Segment("video $next", "audio $next"))
                } else {
                    file.writeText("${job.startSegment}:$next")
                }
                next++
            }
        }

        fun finish() {
            isDone = true
        }

        fun fail() {
            error = IllegalStateException("boom")
            isDone = true
        }

        override fun checkResult() {
            error?.let { throw it }
        }

        override fun avoidFailure(error: Throwable): Boolean = otherWays-- > 0

        override fun setPaused(paused: Boolean) {
            isPaused = paused
        }

        override fun kill() {
            isKilled = true
            if (!endsLater) isDone = true
        }
    }

    override suspend fun start(job: SegmentJob): Run {
        return Run(job).also {
            runs += it
            val fails = failOnStart ||
                (failHardwareOnStart && it.videoEncoder.isHardware) ||
                (failEfficientOnStart && job.plan.usesEfficientCodec)
            if (fails) {
                it.fail()
            } else if (autoFinish) {
                it.writeUntil(job.plan.lastSegment)
                it.finish()
            }
        }
    }
}

class TranscodeSessionManagerTest :
    FunSpec({
        val sessionId = PlaybackSessionId("session")
        val output = tempdir().toPath().resolve("state/link")
        val info = MediaInfo(setOf("matroska"), 600.seconds, video = null, audio = MediaInfo.AudioTrack(0, "aac"))
        val plan = StreamPlan(info, copyVideo = false, copyAudio = false, planSegments(info, 6.seconds))
        val videoPlan = plan.copy(info = info.copy(video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true)))

        fun withManager(
            encoder: FakeEncoder = FakeEncoder(autoFinish = false),
            block: suspend TranscodeSessionManager.(FakeEncoder) -> Unit,
        ): suspend () -> Unit =
            {
                val manager = TranscodeSessionManager(encoder)
                // Otherwise the result depends on the disk of this computer.
                manager.getFreeSpace = { Long.MAX_VALUE }
                try {
                    withTimeout(20.seconds) { manager.block(encoder) }
                } finally {
                    manager.stopAll()
                }
            }

        suspend fun TranscodeSessionManager.start(
            position: Duration = ZERO,
            id: PlaybackSessionId = sessionId,
            streamPlan: StreamPlan = plan,
            limit: Int = 0,
        ) = startSession(id, MediaLinkId("link"), output.resolve("movie.mkv"), output, streamPlan, position, limit)

        suspend fun TranscodeSessionManager.segment(
            index: Int,
            id: PlaybackSessionId = sessionId,
        ) = getFilePathForSegment(id, "link-$index.ts")?.readText()

        /** Start a session with segments up to [last] ready. */
        suspend fun TranscodeSessionManager.startUntil(
            encoder: FakeEncoder,
            last: Int,
            streamPlan: StreamPlan = plan,
            position: Duration = ZERO,
        ) = coroutineScope {
            launch { start(position, streamPlan = streamPlan) }
            eventually(5.seconds) { encoder.runs.single().writeUntil(last) }
            eventually(5.seconds) { getSession(sessionId)?.lastTranscodedSegment shouldBe last }
        }

        fun TranscodeSessionManager.state() = getSession(sessionId).shouldNotBeNull()

        fun TranscodeSessionManager.sessionDir() = Path.of(state().outputPath)

        test("starting fails when ffmpeg fails") {
            withManager(FakeEncoder(autoFinish = false).apply { failOnStart = true }) {
                shouldThrow<StreamStartException> { start() }
                allSessionIds().shouldBeEmpty()
                output.exists() shouldBe false
            }()
        }

        test("starting fails when ffmpeg ends without a segment") {
            withManager {
                coroutineScope {
                    launch { eventually(5.seconds) { it.runs.single().finish() } }
                    shouldThrow<StreamStartException> { start() }
                }
            }()
        }

        test("starting fails when nothing in the file can be decoded") {
            withManager {
                coroutineScope {
                    launch {
                        eventually(5.seconds) {
                            it.runs.single().run {
                                job.outputDir.resolve("link-0.ts").writeText("")
                                finish()
                            }
                        }
                    }
                    shouldThrow<StreamStartException> { start() }
                }
            }()
        }

        test("a cancelled start does not leave ffmpeg running") {
            withManager { encoder ->
                coroutineScope {
                    val start = launch { start() }
                    eventually(5.seconds) { encoder.runs.size shouldBe 1 }
                    start.cancel()
                }
                allSessionIds().shouldBeEmpty()
                encoder.runs.single().isKilled shouldBe true
            }()
        }

        test("unfinished segments are not served") {
            withManager { encoder ->
                startUntil(encoder, 0)
                segment(0) shouldBe "0:0"
                sessionDir().resolve("link-1.ts").exists() shouldBe false
                coroutineScope {
                    val waiting = async { segment(1) }
                    delay(300.milliseconds)
                    waiting.isCompleted shouldBe false
                    encoder.runs.single().writeUntil(1)
                    waiting.await() shouldBe "0:1"
                }
            }()
        }

        test("converting pauses ahead of the player and resumes for it") {
            withManager { encoder ->
                startUntil(encoder, 20)
                val run = encoder.runs.single()
                eventually(5.seconds) { run.isPaused shouldBe true }
                state().state shouldBe State.PAUSED

                segment(5).shouldNotBeNull()
                delay(300.milliseconds)
                run.isPaused shouldBe true

                segment(11).shouldNotBeNull()
                eventually(5.seconds) { run.isPaused shouldBe false }
                run.writeUntil(31)
                eventually(5.seconds) { run.isPaused shouldBe true }
                encoder.runs.size shouldBe 1
            }()
        }

        test("the first segment after a pause is waited for") {
            withManager { encoder ->
                startUntil(encoder, 20)
                val run = encoder.runs.single()
                eventually(5.seconds) { run.isPaused shouldBe true }
                coroutineScope {
                    val waiting = async { segment(21) }
                    eventually(5.seconds) { run.isPaused shouldBe false }
                    run.writeUntil(21)
                    waiting.await() shouldBe "0:21"
                }
            }()
        }

        test("seeking restarts ffmpeg and keeps finished segments") {
            withManager { encoder ->
                startUntil(encoder, 3)
                coroutineScope {
                    val waiting = async { segment(50) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[0].isKilled shouldBe true
                    encoder.runs[1].writeUntil(50)
                    waiting.await() shouldBe "50:50"
                }
                segment(2) shouldBe "0:2"
                coroutineScope {
                    val waiting = async { segment(4) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 3 }
                    encoder.runs[2].writeUntil(4)
                    waiting.await() shouldBe "4:4"
                }
            }()
        }

        test("a request from before a seek stops waiting and does not move ffmpeg back") {
            withManager { encoder ->
                startUntil(encoder, 0)
                coroutineScope {
                    val abandoned = async { segment(2) }
                    delay(200.milliseconds)
                    val seek = async { segment(50) }
                    abandoned.await().shouldBeNull()
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs.last().writeUntil(50)
                    seek.await().shouldNotBeNull()
                }
                encoder.runs.size shouldBe 2
            }()
        }

        test("ffmpeg is restarted once when it fails during playback") {
            withManager { encoder ->
                startUntil(encoder, 3)
                coroutineScope {
                    val waiting = async { segment(4) }
                    delay(200.milliseconds)
                    encoder.runs[0].fail()
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].writeUntil(4)
                    waiting.await() shouldBe "4:4"
                }
                getFailure(sessionId).shouldBeNull()

                encoder.failOnStart = true
                segment(60).shouldBeNull()
                getFailure(sessionId).shouldNotBeNull()
            }()
        }

        test("software continues when a hardware encoder fails in the middle of a stream") {
            withManager { encoder ->
                encoder.hardware = VideoEncoder.NVENC
                startUntil(encoder, 3)
                state().videoEncoder shouldBe "h264_nvenc"
                state().isHardwareEncoded shouldBe true
                coroutineScope {
                    val waiting = async { segment(5) }
                    delay(200.milliseconds)
                    encoder.runs[0].fail()
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].job.startSegment shouldBe 4
                    encoder.runs[1].writeUntil(5)
                    waiting.await() shouldBe "4:5"
                }
                state().videoEncoder shouldBe "libx264"
                state().isHardwareEncoded shouldBe false
                state().state shouldBe State.RUNNING

                // Later seeks don't try it again.
                coroutineScope {
                    val seek = async { segment(50) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 3 }
                    encoder.runs[2].job.allowHardware shouldBe false
                    encoder.runs[2].writeUntil(50)
                    seek.await() shouldBe "50:50"
                }
                getFailure(sessionId).shouldBeNull()
            }()
        }

        test("the hardware is used in other ways before software takes over") {
            withManager { encoder ->
                encoder.hardware = VideoEncoder.VAAPI
                encoder.otherWays = 2
                startUntil(encoder, 3)
                coroutineScope {
                    val waiting = async { segment(5) }
                    repeat(3) { count ->
                        encoder.runs[count].fail()
                        eventually(5.seconds) { encoder.runs.size shouldBe count + 2 }
                    }
                    encoder.runs.map { it.job.allowHardware } shouldBe listOf(true, true, true, false)
                    encoder.runs
                        .last()
                        .job.startSegment shouldBe 4
                    encoder.runs.last().writeUntil(5)
                    waiting.await() shouldBe "4:5"
                }
                getFailure(sessionId).shouldBeNull()
            }()
        }

        test("efficient codecs are tried again on the hardware, as the header only fits them") {
            withManager { encoder ->
                encoder.hardware = VideoEncoder.NVENC
                startUntil(encoder, 3, videoPlan.copy(videoTarget = VideoTarget.HEVC))
                state().videoEncoder shouldBe "hevc_nvenc"
                coroutineScope {
                    val waiting = async { getFilePathForSegment(sessionId, "link-4.mp4")?.readText() }
                    delay(200.milliseconds)
                    encoder.runs[0].fail()
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].job.allowHardware shouldBe true
                    encoder.runs[1].writeUntil(4)
                    waiting.await() shouldBe "4:4"
                }
                state().videoEncoder shouldBe "hevc_nvenc"
            }()
        }

        test("software takes over when a hardware encoder can't start") {
            withManager { encoder ->
                encoder.hardware = VideoEncoder.VAAPI
                encoder.failHardwareOnStart = true
                coroutineScope {
                    launch { start(30.seconds) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].job.startSegment shouldBe 5
                    encoder.runs[1].writeUntil(5)
                }
                segment(5) shouldBe "5:5"
            }()
        }

        test("software takes over when a hardware encoder hangs, but not when it is slow") {
            withManager { encoder ->
                stallTimeout = 1.seconds
                encoder.hardware = VideoEncoder.VAAPI
                startUntil(encoder, 1)
                repeat(4) {
                    delay(500.milliseconds)
                    encoder.runs[0].writeUntil(2 + it)
                }
                encoder.runs.size shouldBe 1
                eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                encoder.runs[0].isKilled shouldBe true
                encoder.runs[1].job.allowHardware shouldBe false
                encoder.runs[1].job.startSegment shouldBe 6
            }()
        }

        test("hardware that hangs before its first segment is replaced soon") {
            withManager { encoder ->
                startTimeout = 500.milliseconds
                encoder.hardware = VideoEncoder.VIDEO_TOOLBOX
                encoder.otherWays = 1
                coroutineScope {
                    launch { start(30.seconds) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[0].isKilled shouldBe true
                    encoder.runs[1].job.run { allowHardware to startSegment } shouldBe (true to 5)
                    encoder.runs[1].writeUntil(5)
                }
                // Later it may take longer.
                delay(1.seconds)
                encoder.runs.size shouldBe 2
                segment(5) shouldBe "5:5"
            }()
        }

        test("hardware has more time for its first segment while ffmpeg works") {
            withManager { encoder ->
                startTimeout = 1.seconds
                encoder.hardware = VideoEncoder.ROCKCHIP
                coroutineScope {
                    launch { start() }
                    eventually(5.seconds) { encoder.runs.size shouldBe 1 }
                    repeat(8) {
                        encoder.runs[0].cpuTime = 100.milliseconds * (it + 1)
                        delay(250.milliseconds)
                    }
                    encoder.runs.size shouldBe 1
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].job.allowHardware shouldBe false
                    encoder.runs[1].writeUntil(0)
                }
            }()
        }

        test("starting fails when software fails as well") {
            val broken = FakeEncoder(autoFinish = false).apply {
                hardware = VideoEncoder.QUICK_SYNC
                failOnStart = true
            }
            withManager(broken) { encoder ->
                shouldThrow<StreamStartException> { start() }
                encoder.runs.map { it.videoEncoder } shouldBe listOf(VideoEncoder.QUICK_SYNC, VideoEncoder.SOFTWARE)
            }()
        }

        test("nothing is started after a session was stopped while its hardware encoder failed") {
            repeat(20) {
                withManager { encoder ->
                    encoder.hardware = VideoEncoder.NVENC
                    startUntil(encoder, 1)
                    encoder.runs[0].fail()
                    delay((it * 10).milliseconds)
                    stopSession(sessionId, deleteOutput = true)
                    val count = encoder.runs.size
                    delay(50.milliseconds)
                    encoder.runs.size shouldBe count
                    encoder.runs.count { run -> !run.isKilled } shouldBe 0
                }()
            }
        }

        test("seeking back to removed segments converts them again") {
            withManager { encoder ->
                maxSessionSize = 1
                startUntil(encoder, 20)
                encoder.runs[0].writeUntil(35)
                segment(15) shouldBe "0:15"
                val dir = sessionDir()
                eventually(5.seconds) { dir.resolve("link-4.ts").exists() shouldBe false }
                state().transcodedSegments.first { it > 0 } shouldBe 5
                // Requested just now, it may still be read.
                dir.resolve("link-0.ts").exists() shouldBe true

                coroutineScope {
                    val waiting = async { segment(2) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[0].isKilled shouldBe true
                    encoder.runs[1].job.startSegment shouldBe 2
                    encoder.runs[1].writeUntil(10)
                    waiting.await() shouldBe "2:2"
                }
                segment(4) shouldBe "2:4"
                segment(10) shouldBe "0:10"
                getFailure(sessionId).shouldBeNull()
            }()
        }

        test("software continues after the last segment when earlier ones were removed") {
            withManager { encoder ->
                maxSessionSize = 1
                encoder.hardware = VideoEncoder.NVENC
                startUntil(encoder, 20)
                segment(18).shouldNotBeNull()
                eventually(5.seconds) { state().transcodedSegments.contains(5) shouldBe false }
                encoder.runs[0].fail()
                eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                encoder.runs[1].job.startSegment shouldBe 21
            }()
        }

        test("a conversion is stopped when nobody watches, and continues where it was") {
            withManager { encoder ->
                pauseTimeout = 1.seconds
                startUntil(encoder, 20, videoPlan)
                val run = encoder.runs.single()
                eventually(5.seconds) { run.isPaused shouldBe true }
                repeat(4) {
                    delay(500.milliseconds)
                    isEncodingVideo shouldBe true
                    segment(it).shouldNotBeNull()
                }
                run.isKilled shouldBe false

                eventually(5.seconds) { run.isKilled shouldBe true }
                state().state shouldBe State.IDLE
                isEncodingVideo shouldBe false
                segment(5) shouldBe "0:5"
                encoder.runs.size shouldBe 1
                coroutineScope {
                    val waiting = async { segment(21) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].job.startSegment shouldBe 21
                    encoder.runs[1].writeUntil(21)
                    waiting.await() shouldBe "21:21"
                }
            }()
        }

        test("requests are served while a conversion is being stopped") {
            repeat(20) {
                withManager { encoder ->
                    pauseTimeout = 100.milliseconds
                    startUntil(encoder, 20)
                    eventually(5.seconds) { encoder.runs[0].isPaused shouldBe true }
                    delay((it * 15).milliseconds)
                    coroutineScope {
                        val waiting = async { segment(21) }
                        eventually(5.seconds) {
                            encoder.runs.last().writeUntil(21)
                            waiting.isCompleted shouldBe true
                        }
                        waiting.await().shouldNotBeNull()
                    }
                }()
            }
        }

        test("a conversion that ignores being paused is stopped") {
            withManager { encoder ->
                startUntil(encoder, 20)
                val run = encoder.runs.single()
                eventually(5.seconds) { run.isPaused shouldBe true }
                run.writeUntil(41)
                eventually(5.seconds) { run.isKilled shouldBe true }
                state().state shouldBe State.IDLE
            }()
        }

        test("only what the player waits for is converted when there is little space") {
            withManager { encoder ->
                getFreeSpace = { 1 }
                startUntil(encoder, 5)
                val run = encoder.runs.single()
                eventually(5.seconds) { run.isPaused shouldBe true }
                (6..30).forEach { index ->
                    coroutineScope {
                        val waiting = async { segment(index) }
                        eventually(5.seconds) {
                            run.isPaused shouldBe false
                            run.writeUntil(index + 5)
                        }
                        waiting.await().shouldNotBeNull()
                    }
                    eventually(5.seconds) { run.isPaused shouldBe true }
                }
                encoder.runs.size shouldBe 1
            }()
        }

        test("an earlier request does not hold up a later one when there is little space") {
            withManager { encoder ->
                getFreeSpace = { 1 }
                startUntil(encoder, 5)
                val run = encoder.runs.single()
                eventually(5.seconds) { run.isPaused shouldBe true }
                coroutineScope {
                    val waiting = async { segment(8) }
                    eventually(5.seconds) { run.isPaused shouldBe false }
                    segment(0).shouldNotBeNull()
                    delay(300.milliseconds)
                    run.isPaused shouldBe false
                    run.writeUntil(8)
                    waiting.await() shouldBe "0:8"
                }
                eventually(5.seconds) { run.isPaused shouldBe true }
            }()
        }

        test("the limit is for sessions that encode video") {
            withManager(FakeEncoder()) {
                val (second, third) = listOf("second", "third").map(::PlaybackSessionId)
                start(streamPlan = videoPlan, limit = 1)
                shouldThrow<StreamStartException> { start(id = second, streamPlan = videoPlan, limit = 1) }
                    .message!!
                    .encodeToByteArray()
                    .size shouldBeLessThan 124 // The most that fits when a WebSocket is closed.
                allSessionIds() shouldBe listOf(sessionId)
                start(id = second, streamPlan = videoPlan.copy(copyVideo = true), limit = 1)
                start(id = third, limit = 1)

                stopSession(sessionId, deleteOutput = true)
                start(streamPlan = videoPlan, limit = 1)
                stopSession(second, deleteOutput = true)
                start(id = second, streamPlan = videoPlan, limit = 2)
            }()
        }

        test("sessions that start together do not exceed the limit") {
            repeat(20) {
                withManager(FakeEncoder()) {
                    val results = coroutineScope {
                        (0..<8)
                            .map {
                                async(
                                    Dispatchers.IO,
                                ) { runCatching { start(id = PlaybackSessionId("$it"), streamPlan = videoPlan, limit = 2) } }
                            }.awaitAll()
                    }
                    results.count { it.isSuccess } shouldBe 2
                    allSessionIds().size shouldBe 2
                }()
            }
        }

        test("a segment missing at the end of the file is not waited for") {
            withManager { encoder ->
                // From the beginning it would be too far ahead of the player, which stops the conversion.
                startUntil(encoder, plan.lastSegment - 2, position = plan.segmentStarts[plan.lastSegment - 4])
                coroutineScope {
                    val waiting = async { segment(plan.lastSegment) }
                    // It is converted again when the first run was over before the request.
                    eventually(5.seconds) {
                        encoder.runs.forEach { it.finish() }
                        waiting.isCompleted shouldBe true
                    }
                    waiting.await().shouldBeNull()
                }
                getFailure(sessionId).shouldBeNull()
            }()
        }

        test("every segment of a finished conversion is served") {
            withManager(FakeEncoder()) { encoder ->
                start(590.seconds)
                coroutineScope { (98..99).map { async { segment(it) } }.awaitAll() } shouldBe listOf("98:98", "98:99")
                segment(100).shouldBeNull()
                segment(99999999).shouldBeNull()
                encoder.runs.size shouldBe 1
            }()
        }

        test("only one conversion is left running after quick seeks") {
            repeat(20) {
                withManager { encoder ->
                    startUntil(encoder, 0)
                    val requests = CoroutineScope(Dispatchers.IO)
                    listOf(10, 80, 30, 60, 45).forEach { requests.launch { segment(it) } }
                    eventually(5.seconds) { encoder.runs.size shouldBe 6 }
                    eventually(5.seconds) { encoder.runs.count { !it.isKilled } shouldBe 1 }
                    requests.cancel()
                    stopAll()
                    encoder.runs.count { !it.isKilled } shouldBe 0
                }()
            }
        }

        test("sessions in the same directory do not delete each other's files") {
            withManager(FakeEncoder()) { encoder ->
                val other = PlaybackSessionId("other")
                start()
                start(id = other)
                encoder.runs.size shouldBe 2
                stopSession(sessionId, deleteOutput = true)
                segment(0).shouldBeNull()
                segment(0, other) shouldBe "0:0"

                start()
                stopSession(other, deleteOutput = true)
                segment(0) shouldBe "0:0"
            }()
        }

        test("segments left by an earlier session are not reused") {
            withManager(FakeEncoder()) {
                start()
                stopSession(sessionId, deleteOutput = false)
                val stale = output.resolve("old").createDirectories().resolve("link-0.ts")
                stale.writeText("stale")
                start()
                segment(0) shouldBe "0:0"
                stale.exists() shouldBe false
            }()
        }

        val sizes = listOf(3_000_000, 1_500_000, 700_000).map { videoPlan.copy(maxBitrate = it) }

        suspend fun TranscodeSessionManager.segment(
            size: Int,
            index: Int,
        ) = getFilePathForSegment(sessionId, "link-s$size-$index.ts")?.readText()

        /** Start with the size in the middle and segments up to [last]. */
        suspend fun TranscodeSessionManager.startSizes(
            encoder: FakeEncoder,
            last: Int,
        ) = coroutineScope {
            launch { startSession(sessionId, MediaLinkId("link"), output.resolve("movie.mkv"), output, sizes[1], ZERO, 1, sizes) }
            eventually(5.seconds) { encoder.runs.single().writeUntil(last) }
            eventually(5.seconds) { state().lastTranscodedSegment shouldBe last }
        }

        test("only the size that is requested is converted, and those before stay available") {
            withManager { encoder ->
                startSizes(encoder, 3)
                encoder.runs[0].job.plan shouldBe sizes[1]
                getSizes(sessionId) shouldBe sizes
                getPlan(sessionId) shouldBe sizes[1]
                segment(1, 0) shouldBe "0:0"
                segment(3, 0).shouldBeNull()
                segment(0).shouldBeNull()
                coroutineScope {
                    val waiting = async { segment(0, 2) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[0].isKilled shouldBe true
                    encoder.runs[1].job.let { it.plan to it.startSegment } shouldBe (sizes[0] to 2)
                    encoder.runs[1].writeUntil(4)
                    waiting.await() shouldBe "2:2"
                }
                state().run { state to lastTranscodedSegment } shouldBe (State.RUNNING to 4)

                // Going back only needs an encoder after what is there.
                coroutineScope {
                    val waiting = async { segment(1, 3) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 3 }
                    encoder.runs[1].isKilled shouldBe true
                    encoder.runs[2].job.let { it.plan to it.startSegment } shouldBe (sizes[1] to 4)
                    waiting.await() shouldBe "0:3"
                }
                encoder.runs.count { !it.isKilled } shouldBe 1
                getFailure(sessionId).shouldBeNull()
            }()
        }

        test("a paused encoder is stopped when the player uses what it has of another size") {
            withManager { encoder ->
                startSizes(encoder, 20)
                eventually(5.seconds) { encoder.runs[0].isPaused shouldBe true }
                coroutineScope {
                    val waiting = async { segment(2, 0) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].writeUntil(15)
                    waiting.await().shouldNotBeNull()
                }
                segment(1, 1).shouldNotBeNull()
                eventually(5.seconds) { encoder.runs[1].isKilled shouldBe true }
                encoder.runs.size shouldBe 2
            }()
        }

        test("another size only starts once the encoder before has ended") {
            withManager { encoder ->
                startSizes(encoder, 20)
                coroutineScope {
                    val waiting = async { segment(2, 0) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].endsLater = true
                    encoder.runs[1].writeUntil(0)
                    waiting.await().shouldNotBeNull()
                }
                segment(1, 1).shouldNotBeNull()
                eventually(5.seconds) { encoder.runs[1].isKilled shouldBe true }
                coroutineScope {
                    val waiting = async { segment(0, 1) }
                    delay(300.milliseconds)
                    encoder.runs.size shouldBe 2
                    encoder.runs[1].finish()
                    eventually(5.seconds) { encoder.runs.size shouldBe 3 }
                    encoder.runs[2].writeUntil(1)
                    waiting.await() shouldBe "1:1"
                }
            }()
        }

        test("another size waits for what was requested before, with a single encoder") {
            withManager { encoder ->
                startSizes(encoder, 0)
                coroutineScope {
                    val first = async { segment(1, 1) }
                    delay(200.milliseconds)
                    val second = async { segment(2, 2) }
                    delay(500.milliseconds)
                    encoder.runs.size shouldBe 1
                    encoder.runs[0].writeUntil(1)
                    first.await() shouldBe "0:1"
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[0].isKilled shouldBe true
                    encoder.runs[1].writeUntil(2)
                    second.await() shouldBe "2:2"
                }
            }()
        }

        test("seeking with another size does not wait for the old position") {
            withManager { encoder ->
                startSizes(encoder, 0)
                coroutineScope {
                    val abandoned = async { segment(1, 1) }
                    delay(200.milliseconds)
                    val seek = async { segment(2, 60) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    abandoned.await().shouldBeNull()
                    encoder.runs[1].writeUntil(60)
                    seek.await() shouldBe "60:60"
                }
                getFailure(sessionId).shouldBeNull()
            }()
        }

        test("quick changes between sizes leave one encoder, and none after the end") {
            repeat(20) {
                withManager { encoder ->
                    startSizes(encoder, 0)
                    val requests = CoroutineScope(Dispatchers.IO)
                    repeat(6) { i -> requests.launch { segment(i % 3, 10 * i) } }
                    delay(300.milliseconds)
                    eventually(5.seconds) { encoder.runs.count { !it.isKilled } shouldBe 1 }
                    requests.cancel()
                    stopAll()
                    encoder.runs.count { !it.isKilled } shouldBe 0
                    output.exists() shouldBe false
                }()
            }
        }

        test("hardware that failed is not used for other sizes") {
            withManager { encoder ->
                encoder.hardware = VideoEncoder.NVENC
                startSizes(encoder, 0)
                encoder.runs[0].fail()
                eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                coroutineScope {
                    launch { segment(0, 1) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 3 }
                    encoder.runs[2].job.allowHardware shouldBe false
                    encoder.runs[2].writeUntil(1)
                }
            }()
        }

        test("hardware that fails isn't replaced when players have the header of its segments") {
            withManager { encoder ->
                encoder.hardware = VideoEncoder.NVENC
                encoder.writesMp4 = true
                val plan = videoPlan.copy(format = StreamFormat.DASH)
                coroutineScope {
                    launch { startSession(sessionId, MediaLinkId("link"), output.resolve("movie.mkv"), output, plan, ZERO) }
                    eventually(5.seconds) { encoder.runs.single().writeUntil(0) }
                }
                encoder.runs[0].fail()
                eventually(5.seconds) { state().state shouldBe State.IDLE }
                encoder.runs.size shouldBe 1
            }()
        }

        test("software goes on when players have its header, even if there is hardware again") {
            withManager { encoder ->
                encoder.writesMp4 = true
                val plan = videoPlan.copy(format = StreamFormat.DASH)
                coroutineScope {
                    launch { startSession(sessionId, MediaLinkId("link"), output.resolve("movie.mkv"), output, plan, ZERO) }
                    eventually(5.seconds) { encoder.runs.single().writeUntil(0) }
                }
                encoder.hardware = VideoEncoder.NVENC
                coroutineScope {
                    val seek = async { getSegment(sessionId, size = 0, segment = 50) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].job.allowHardware shouldBe false
                    encoder.runs[1].writeUntil(50)
                    seek.await().shouldNotBeNull()
                }
            }()
        }

        test("audio of any size is used without another encoder") {
            withManager { encoder ->
                encoder.writesMp4 = true
                val dashSizes = sizes.map { it.copy(format = StreamFormat.DASH) }
                coroutineScope {
                    launch {
                        startSession(sessionId, MediaLinkId("link"), output.resolve("movie.mkv"), output, dashSizes[1], ZERO, 1, dashSizes)
                    }
                    eventually(5.seconds) { encoder.runs.single().writeUntil(3) }
                }
                eventually(5.seconds) { state().lastTranscodedSegment shouldBe 3 }
                coroutineScope {
                    // The header comes with the segments, from where the player is.
                    val header = async { getHeader(sessionId, size = 0) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].job.plan shouldBe dashSizes[0]
                    encoder.runs[1].writeUntil(0)
                    header.await().shouldNotBeNull()
                }
                getSegmentOfAnySize(sessionId, 0)?.fileName.toString() shouldBe "link-s0-0.mp4"
                getSegmentOfAnySize(sessionId, 3)?.fileName.toString() shouldBe "link-s1-3.mp4"
                getSegmentOfAnySize(sessionId, 1000).shouldBeNull()
                encoder.runs.size shouldBe 2
                getPlan(sessionId) shouldBe dashSizes[0]
                getHeader(sessionId, size = 3).shouldBeNull()
            }()
        }

        test("all sizes share the space of one stream") {
            withManager { encoder ->
                maxSessionSize = 70
                startSizes(encoder, 20)
                val dir = sessionDir()
                coroutineScope {
                    val waiting = async { segment(2, 0) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 2 }
                    encoder.runs[1].writeUntil(19)
                    waiting.await().shouldNotBeNull()
                }
                // The first one may still be read.
                eventually(5.seconds) { (1..20).count { dir.resolve("link-s1-$it.ts").exists() } shouldBe 0 }
                (0..19).all { dir.resolve("link-s2-$it.ts").exists() } shouldBe true
                coroutineScope {
                    val waiting = async { segment(1, 5) }
                    eventually(5.seconds) { encoder.runs.size shouldBe 3 }
                    encoder.runs[2].writeUntil(5)
                    waiting.await() shouldBe "5:5"
                }
            }()
        }
    })
