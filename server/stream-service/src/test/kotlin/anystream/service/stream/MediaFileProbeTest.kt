/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import anystream.models.DynamicRange
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import com.github.kokorin.jaffree.ffprobe.FFprobeResult
import com.github.kokorin.jaffree.ffprobe.SideData
import com.github.kokorin.jaffree.ffprobe.Stream
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Path

/** Checks what is known about real files. */
@EnabledIf(FFmpegInstalled::class)
class MediaFileProbeTest :
    FunSpec({
        val dir = tempdir().toPath()

        fun ffmpeg(vararg arguments: String) {
            val process = ProcessBuilder("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", *arguments)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }

        suspend fun probe(file: Path) = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }.probeFile(file).shouldNotBeNull()

        suspend fun probe(
            name: String,
            vararg options: String,
            audio: String = "sine=d=1",
        ): MediaInfo {
            val video = "testsrc2=s=320x192:r=30000/1001:d=1"
            val file = dir.resolve(name)
            ffmpeg("-f", "lavfi", "-i", video, "-f", "lavfi", "-i", audio, *options, "$file")
            return probe(file)
        }

        val h264 = arrayOf("-c:v", "libx264", "-pix_fmt", "yuv420p")
        val hevc = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-pix_fmt", "yuv420p10le")

        test("containers") {
            listOf("mp4", "mov", "mkv", "ts").forEach { probe("container.$it", *h264, "-c:a", "aac").container shouldBe it }
            probe("container.avi", "-c:v", "mpeg4", "-c:a", "mp3").container shouldBe "avi"
            probe("container.webm", "-c:v", "libvpx-vp9", "-c:a", "libopus").container shouldBe "webm"
            probe("container.nut", *h264, "-c:a", "aac").container shouldBe null
        }

        test("h264 and aac") {
            val info = probe("plain.mp4", *h264, "-level", "4.1", "-c:a", "aac")
            val video = info.video.shouldNotBeNull()
            video.profile shouldBe "High"
            video.level shouldBe 41
            video.bitDepth shouldBe 8
            video.frameRate shouldBe 30000 / 1001.0
            video.codecTag shouldBe "avc1"
            video.dynamicRange shouldBe DynamicRange.SDR
            video.isInterlaced shouldBe false
            video.rotation shouldBe 0
            info.audio shouldBe MediaInfo.AudioTrack(1, "aac", position = 0, channels = 1, profile = "LC")
        }

        test("10 bit video") {
            val h264High10 = probe("high10.mkv", "-c:v", "libx264", "-pix_fmt", "yuv420p10le").video.shouldNotBeNull()
            h264High10.profile shouldBe "High 10"
            h264High10.bitDepth shouldBe 10

            listOf("hvc1", "hev1").forEach { tag ->
                val video = probe("$tag.mp4", *hevc, "-x265-params", "log-level=none", "-tag:v", tag).video.shouldNotBeNull()
                video.profile shouldBe "Main 10"
                video.bitDepth shouldBe 10
                video.codecTag shouldBe tag
            }
        }

        test("dynamic ranges") {
            mapOf("smpte2084" to DynamicRange.HDR10, "arib-std-b67" to DynamicRange.HLG).forEach { (transfer, range) ->
                val params = "log-level=none:colorprim=bt2020:transfer=$transfer:colormatrix=bt2020nc"
                probe("$transfer.mkv", *hevc, "-x265-params", params).video?.dynamicRange shouldBe range
            }
        }

        test("vp9 has no level") {
            val video = probe("vp9.webm", "-c:v", "libvpx-vp9", "-pix_fmt", "yuv420p").video.shouldNotBeNull()
            video.profile shouldBe "Profile 0"
            video.level shouldBe null
        }

        test("interlaced video") {
            probe("interlaced.mkv", *h264, "-flags", "+ildct+ilme", "-x264-params", "tff=1").video?.isInterlaced shouldBe true
        }

        test("rotated video") {
            probe("unrotated.mp4", *h264)
            listOf("mp4", "mkv").forEach { type ->
                val file = dir.resolve("rotated.$type")
                ffmpeg("-display_rotation", "90", "-i", "${dir.resolve("unrotated.mp4")}", "-c", "copy", "$file")
                val video = probe(file).video.shouldNotBeNull()
                video.rotation shouldBe 90
                video.width shouldBe 320
            }
        }

        test("a single frame has no frame rate") {
            val file = dir.resolve("frame.mkv")
            ffmpeg("-f", "lavfi", "-i", "color=s=64x64", "-frames:v", "1", "-fps_mode", "vfr", "-c:v", "ffv1", "$file")
            probe(file)
        }

        test("the default audio track") {
            val tracks = arrayOf("-map", "0:v", "-map", "1:a", "-map", "1:a", "-disposition:a:0", "0", "-disposition:a:1", "default")
            val info = probe(
                "tracks.mkv",
                *tracks,
                *h264,
                "-c:a:0",
                "aac",
                "-c:a:1",
                "ac3",
                audio = "anullsrc=channel_layout=5.1:d=1",
            )
            info.audio shouldBe MediaInfo.AudioTrack(2, "ac3", position = 1, channels = 6)
            info.audioTracks.map { Triple(it.index, it.codec, it.isDefault) } shouldBe
                listOf(Triple(0, "aac", false), Triple(1, "ac3", true))
            MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
                .probeFile(dir.resolve("tracks.mkv")) { it.first() }
                ?.audio
                ?.run { index to position } shouldBe (1 to 0)
        }

        test("all kinds of pcm have one name") {
            listOf("pcm_s16le", "pcm_s24le").forEach { probe("$it.mov", *h264, "-c:a", it).audio?.codec shouldBe "pcm" }
        }

        // There are no files with these to generate.
        fun probeStream(configure: Stream.() -> Unit): suspend () -> MediaInfo =
            {
                val stream = mockk<Stream>(relaxed = true) {
                    every { disposition } returns null
                    every { getTag(any()) } returns null
                    every { sideDataList } returns null
                    configure()
                }
                val result = mockk<FFprobeResult> {
                    every { streams } returns listOf(stream)
                    every { packets } returns emptyList()
                    every { format } returns mockk {
                        every { startTime } returns 0f
                        every { duration } returns 60f
                        every { formatName } returns "matroska,webm"
                    }
                }
                val ffprobe = mockk<FFprobe> {
                    every { setLogLevel(any()) } returns this@mockk
                    every { setInput(any<Path>()) } returns this@mockk
                    every { setShowFormat(any()) } returns this@mockk
                    every { setShowStreams(any()) } returns this@mockk
                    every { setSelectStreams(any<String>()) } returns this@mockk
                    every { setReadIntervals(any()) } returns this@mockk
                    every { setShowEntries(any()) } returns this@mockk
                    every { execute() } returns result
                }
                MediaFileProbe { ffprobe }.probeFile(Path.of("movie.mkv")).shouldNotBeNull()
            }

        test("dolby vision counts as such without a compatible base layer") {
            mapOf(0L to DynamicRange.DOLBY_VISION, 1L to DynamicRange.HDR10).forEach { (compatibility, range) ->
                val info = probeStream {
                    every { codecType } returns StreamType.VIDEO
                    every { codecName } returns "hevc"
                    every { colorTransfer } returns "smpte2084"
                    every { sideDataList } returns listOf(
                        mockk<SideData> {
                            every { rotation } returns null
                            every { getLong("dv_bl_signal_compatibility_id") } returns compatibility
                        },
                    )
                }
                info().video?.dynamicRange shouldBe range
            }
        }

        test("eac3 with atmos has its own name") {
            mapOf("Dolby Digital Plus + Dolby Atmos" to "eac3_joc", null to "eac3").forEach { (profileName, codec) ->
                val info = probeStream {
                    every { codecType } returns StreamType.AUDIO
                    every { codecName } returns "eac3"
                    every { profile } returns profileName
                }
                info().audio?.codec shouldBe codec
            }
        }
    })
