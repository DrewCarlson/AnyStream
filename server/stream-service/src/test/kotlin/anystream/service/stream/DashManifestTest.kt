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

import anystream.models.AudioTrack
import anystream.models.DynamicRange
import anystream.models.StreamFormat
import anystream.models.SubtitleTrack
import anystream.models.VideoLimit
import anystream.service.stream.encoding.VideoTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class DashManifestTest :
    FunSpec({
        val video = MediaInfo.VideoTrack(0, "hevc", 3840, 2160, hasBFrames = true, frameRate = 24000 / 1001.0, bitrate = 30_000_000)
        val copied = StreamPlan(
            info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 20_500.milliseconds,
                video = video,
                audio = MediaInfo.AudioTrack(1, "eac3", channels = 6, bitrate = 640_000),
                bitrate = 31_000_000,
            ),
            copyVideo = true,
            copyAudio = true,
            segmentStarts = listOf(ZERO, 5.seconds, 10.seconds, 11_250.milliseconds),
            format = StreamFormat.DASH,
        )
        val encoded = copied.copy(
            copyVideo = false,
            copyAudio = false,
            segmentStarts = listOf(ZERO, 6.seconds, 12.seconds, 18.seconds),
            maxBitrate = 5_000_000,
            encodeLimit = VideoLimit(1920, 1080, 60),
        )

        fun NodeList.elements() = List(length) { item(it) }.filterIsInstance<Element>()

        fun Element.find(name: String) = getElementsByTagName(name).elements()

        fun Element.property(
            name: String,
            scheme: String,
        ) = find(name).singleOrNull { it.getAttribute("schemeIdUri").endsWith(scheme) }?.getAttribute("value")

        fun manifestOf(
            plan: StreamPlan,
            sizes: List<StreamPlan> = listOf(plan),
            audio: AudioTrack? = null,
            subtitles: List<SubtitleTrack> = emptyList(),
        ): Element {
            val manifest = createDashManifest("token", sizes, plan, Mp4Header(createMp4Header()), audio, subtitles)
            return DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(manifest.byteInputStream())
                .documentElement
        }

        fun Element.set(type: String) = find("AdaptationSet").single { it.getAttribute("contentType") == type }

        /** When each segment starts, and when the last one ends. */
        fun Element.times(): List<Duration> {
            var time = 0L
            val starts = find("S").flatMap { entry ->
                entry.getAttribute("t").toLong() shouldBe time
                List((entry.getAttribute("r").toIntOrNull() ?: 0) + 1) { time.also { time += entry.getAttribute("d").toLong() } }
            }
            return (starts + time).map { it.milliseconds }
        }

        test("all tracks have the segments of the plan") {
            val subtitles = listOf(SubtitleTrack("embedded-2", "subrip", "eng"))
            listOf(copied, encoded).forEach { plan ->
                val manifest = manifestOf(plan, subtitles = subtitles)
                manifest.getAttribute("type") shouldBe "static"
                manifest.getAttribute("mediaPresentationDuration") shouldBe "PT20.500S"
                listOf("video", "audio", "text").forEach { type ->
                    manifest.set(type).times() shouldBe plan.segmentStarts + plan.runtime
                    manifest
                        .set(type)
                        .find("SegmentTemplate")
                        .single()
                        .getAttribute("startNumber") shouldBe "0"
                }
            }
            manifestOf(encoded).set("video").find("S").map { it.getAttribute("r") } shouldContainExactly listOf("2", "")
        }

        test("video and audio are described separately") {
            val manifest = manifestOf(copied, audio = AudioTrack(0, "eac3", 6, "ger", "Kinoton & <mehr>"))
            manifest.set("video").run {
                getAttribute("startWithSAP") shouldBe ""
                val template = find("SegmentTemplate").single()
                template.getAttribute("initialization") shouldBe "\$RepresentationID\$/init.mp4?token=token"
                template.getAttribute("media") shouldBe "\$RepresentationID\$/\$Number\$.mp4?token=token"
                find("Representation").single().run {
                    listOf("id", "bandwidth", "codecs", "width", "height", "frameRate").map(::getAttribute) shouldBe
                        listOf("video-0", "30000000", "avc1.640028", "3840", "2160", "24000/1001")
                }
            }
            manifest.set("audio").run {
                getAttribute("lang") shouldBe "de"
                find("Label").single().textContent shouldBe "German - Kinoton & <mehr> · 5.1 Dolby Digital Plus"
                property("AudioChannelConfiguration", "audio_channel_configuration:2011") shouldBe "6"
                property("Role", "role:2011") shouldBe "main"
                find("Representation").single().run {
                    listOf("id", "bandwidth", "codecs").map(::getAttribute) shouldBe listOf("audio", "640000", "mp4a.40.2")
                }
            }
            manifest.find("AdaptationSet").size shouldBe 2
            val silent = copied.copy(info = copied.info.copy(audio = null))
            manifestOf(silent).find("AdaptationSet").size shouldBe 1
        }

        test("the purpose of audio and subtitles") {
            fun audioWith(track: AudioTrack): Pair<String?, String?> {
                val audio = manifestOf(copied, audio = track).set("audio")
                return audio.property("Role", "role:2011") to audio.property("Accessibility", "role:2011")
            }
            audioWith(AudioTrack(0, "eac3", isCommentary = true)) shouldBe ("commentary" to null)
            audioWith(AudioTrack(0, "eac3", isAudioDescription = true)) shouldBe ("main" to "description")

            val subtitles = listOf(
                SubtitleTrack("a", "subrip", isForced = true),
                SubtitleTrack("b", "subrip", isHearingImpaired = true),
                SubtitleTrack("c", "subrip", isCommentary = true),
                SubtitleTrack("d", "subrip"),
            )
            val text = manifestOf(copied, subtitles = subtitles).find("AdaptationSet").filter { it.getAttribute("mimeType") == "text/vtt" }
            text.map { it.property("Role", "role:2011") } shouldBe listOf("forced-subtitle", "caption", "commentary", "subtitle")
            text
                .first()
                .find("SegmentTemplate")
                .single()
                .getAttribute("media") shouldBe "subtitles/a/\$Number\$.vtt?token=token"
        }

        test("every size is listed, starting with the one that is prepared") {
            val sizes = listOf(1080 to 5_000_000, 720 to 3_000_000).map { (height, bitrate) ->
                encoded.copy(maxBitrate = bitrate, encodeLimit = VideoLimit(height * 16 / 9, height, 60))
            }
            val representations = manifestOf(sizes[1], sizes).set("video").find("Representation")
            representations.map { it.getAttribute("id") } shouldBe listOf("video-1", "video-0")
            representations.map { it.getAttribute("bandwidth") } shouldBe listOf("3000000", "5000000")
            representations.map { it.getAttribute("height") } shouldBe listOf("720", "1080")
            representations.map { it.getAttribute("codecs") } shouldBe listOf("avc1.4d401f", "avc1.4d4028")
            findVideoSize("video-1") shouldBe 1
            listOf("audio", "video-", "video-x", "1").mapNotNull(::findVideoSize).shouldBeEmpty()
        }

        test("only video that is still HDR is listed as such") {
            fun transferOf(plan: StreamPlan) = manifestOf(plan).property("SupplementalProperty", "TransferCharacteristics")

            fun StreamPlan.with(range: DynamicRange) = copy(info = info.copy(video = video.copy(dynamicRange = range)))
            transferOf(copied.with(DynamicRange.HDR10)) shouldBe "16"
            transferOf(copied.with(DynamicRange.HLG)) shouldBe "18"
            transferOf(copied) shouldBe null
            transferOf(encoded.with(DynamicRange.HDR10)) shouldBe null
            transferOf(encoded.with(DynamicRange.HDR10).copy(videoTarget = VideoTarget.HEVC_HDR10)) shouldBe "16"
            manifestOf(copied.with(DynamicRange.HDR10)).run {
                property("SupplementalProperty", "ColourPrimaries") shouldBe "9"
                property("SupplementalProperty", "MatrixCoefficients") shouldBe "9"
            }
        }

        test("frame rates are exact") {
            fun rateOf(frameRate: Double?) =
                manifestOf(copied.copy(info = copied.info.copy(video = video.copy(frameRate = frameRate))))
                    .set("video")
                    .find("Representation")
                    .single()
                    .getAttribute("frameRate")
            listOf(25.0, 29.97, 59.94, 12.5, null).map(::rateOf) shouldBe listOf("25", "30000/1001", "60000/1001", "12500/1000", "")
        }
    })
