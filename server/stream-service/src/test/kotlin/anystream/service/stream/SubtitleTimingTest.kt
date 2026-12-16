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

import anystream.db.TitleTracks
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackRequest
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.service.stream.subtitle.parseWebVtt
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.nio.file.FileSystems
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val FRAME_TIME = 1 / 25.0

/** Compares the timestamps of what ffmpeg writes with those that players get for the subtitles. */
@EnabledIf(FFmpegInstalled::class)
class SubtitleTimingTest :
    FunSpec({
        val dir = tempdir().toPath()
        val linkId = MediaLinkId("link")

        fun run(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return output
        }

        /** The picture is white exactly while the subtitle is shown, across the end of a segment. */
        fun createFile(
            name: String,
            vararg options: String,
        ): Path {
            val subtitles = dir.resolve("white.srt").apply { writeText("1\n00:00:17,000 --> 00:00:19,000\nwhite\n") }
            val video = "color=black:s=160x90:r=25:d=30,drawbox=enable='between(t,16.99,18.97)':t=fill:color=white"
            val file = dir.resolve(name)
            run(
                "$FFMPEG_DIR/ffmpeg",
                *"-y -loglevel error -f lavfi -i $video -f lavfi -i sine=d=30 -i $subtitles".split(" ").toTypedArray(),
                *"-map 0 -map 1 -map 2 -c:s srt -c:a aac -g 50 -sc_threshold 0".split(" ").toTypedArray(),
                *options,
                "$file",
            )
            return file
        }

        /** The timestamps of all white frames. */
        fun whiteFrames(
            header: Path?,
            segment: Path,
        ): List<Double> {
            val file = dir.resolve("segment").apply { writeBytes((header?.readBytes() ?: byteArrayOf()) + segment.readBytes()) }
            return run(
                "$FFMPEG_DIR/ffprobe",
                *"-loglevel quiet -f lavfi -i movie=$file,signalstats".split(" ").toTypedArray(),
                *"-show_entries frame=pts_time:frame_tags=lavfi.signalstats.YAVG -of csv=p=0".split(" ").toTypedArray(),
            ).lines()
                .filter { it.isNotBlank() }
                .map { line -> line.split(",").take(2).map(String::toDouble) }
                .filter { (_, brightness) -> brightness > 128 }
                .map { (time) -> time }
        }

        suspend fun checkTimes(
            file: Path,
            videoCodecs: List<String>,
            startAt: Duration,
            check: (StreamPlan) -> Unit,
        ) {
            val userId = UserId("user")
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchMediaLink(any(), any()) } returns mockk<MediaLink> {
                    every { id } returns linkId
                    every { filePath } returns "$file"
                    every { metadataId } returns MetadataId("movie")
                    every { rootMetadataId } returns null
                    every { mediaKind } returns MediaKind.MOVIE
                    every { extraType } returns null
                }
                coEvery { fetchRelatedFiles(any(), any()) } returns emptyList()
                coEvery { fetchTrackPreferences(any()) } returns TrackPreferences()
                coEvery { fetchTitleTracks(any(), any()) } returns TitleTracks()
                coEvery { fetchMaxVideoEncodings() } returns 0
                coEvery { fetchLimits(any(), any()) } returns StreamLimits(userId, UserStreamLimits())
                coEvery { fetchLatestPosition(any(), any(), any()) } returns null
                coEvery { fetchPlaybackState(any(), any()) } returns PlaybackState(
                    id = PlaybackStateId("state"),
                    mediaLinkId = linkId,
                    metadataId = MetadataId("movie"),
                    userId = userId,
                    position = startAt,
                    runtime = 30.seconds,
                    createdAt = Clock.System.now(),
                    updatedAt = Clock.System.now(),
                )
            }
            val manager = TranscodeSessionManager(createSegmentEncoder(VideoEncoder.SOFTWARE))
            val service = StreamService(
                queries = queries,
                mediaFileProbe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) },
                transcodeSessionManager = manager,
                subtitleExtractor = SubtitleExtractor(dir.resolve("cache")) { KillableFFmpeg(FFMPEG_DIR!!.resolve("ffmpeg")) },
                recorder = PlaybackRecorder(mockk(relaxed = true)),
                listenRecorder = mockk(),
                transcodePath = dir.resolve("transcode"),
                fs = FileSystems.getDefault(),
            )
            try {
                val session = service.startPlayback(
                    linkId,
                    userId,
                    emptySet(),
                    PlaybackRequest(videoCodecs, listOf("aac")),
                    isAtHome = true,
                )
                val plan = manager.getPlan(session.id).shouldNotBeNull().also(check)
                val track = session.tracks.text
                    .single()
                    .id

                suspend fun getFile(name: String) =
                    service.getFilePathForSegment(linkId, session.token, "link-$name.${plan.segmentExtension}").shouldNotBeNull()

                // ffprobe moves the frames in fMP4 by the largest negative offset, up to 2 b-frames here. Players don't.
                val tolerance = if (plan.isFmp4) FRAME_TIME * 3 else FRAME_TIME
                val header = if (plan.isFmp4) getFile("init") else null
                val segments = listOf(17.seconds, 18.9.seconds).map(plan::segmentAt).distinct()
                withClue("The subtitle has to be in two of ${plan.segmentStarts}") { segments.size shouldBe 2 }
                segments.forEach { index ->
                    withClue("${file.fileName} from $startAt, segment $index") {
                        val subtitles = service.getSubtitleSegment(linkId, session.token, track, index).shouldNotBeNull()
                        val timestamp = Regex("MPEGTS:(\\d+),LOCAL:00:00:00.000").find(subtitles).shouldNotBeNull()
                        val offset = timestamp.groupValues[1].toLong() / 90_000.0
                        val cue = parseWebVtt(subtitles).single()
                        val frames = whiteFrames(header, getFile("$index")).shouldNotBeEmpty()
                        if (index == segments.first()) {
                            frames.min() shouldBe (cue.start.toDouble(SECONDS) + offset plusOrMinus tolerance)
                        } else {
                            frames.max() + FRAME_TIME shouldBe (cue.end.toDouble(SECONDS) + offset plusOrMinus tolerance)
                        }
                    }
                }
                val black = service.getSubtitleSegment(linkId, session.token, track, 0).shouldNotBeNull()
                parseWebVtt(black) shouldBe emptyList()
                service.getSubtitleSegment(linkId, session.token, track, plan.lastSegment + 1) shouldBe null
            } finally {
                service.stopAll()
            }
        }

        test("the subtitles of copied and converted video are shown on time, also after seeking") {
            val h264 = createFile("h264.mkv", "-c:v", "libx264", "-pix_fmt", "yuv420p")
            val hevc =
                createFile("hevc.mkv", "-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none:keyint=50:scenecut=0")
            listOf(ZERO, 13.seconds).forEach { position ->
                checkTimes(h264, listOf("h264"), position) { it.copyVideo shouldBe true }
                checkTimes(h264, emptyList(), position) { it.copyVideo shouldBe false }
                checkTimes(hevc, listOf("h265"), position) { it.isFmp4 shouldBe true }
            }
        }

        test("the subtitles of files that don't start at zero are shown on time") {
            val file = createFile("late.mkv", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-output_ts_offset", "7")
            checkTimes(file, listOf("h264"), ZERO) { it.info.start shouldBe 7.seconds }
            checkTimes(file, emptyList(), 13.seconds) { it.copyVideo shouldBe false }
        }
    })
