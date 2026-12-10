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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.io.path.writeBytes

private const val VIDEO_ID = 1
private const val AUDIO_ID = 2

private fun box(
    type: String,
    vararg content: Any,
): ByteArray {
    val bytes = content.fold(byteArrayOf()) { all, part ->
        all + when (part) {
            is Int -> ByteBuffer.allocate(4).putInt(part).array()
            is String -> part.toByteArray()
            else -> part as ByteArray
        }
    }
    return ByteBuffer
        .allocate(8 + bytes.size)
        .putInt(8 + bytes.size)
        .put(type.toByteArray())
        .put(bytes)
        .array()
}

private fun track(
    id: Int,
    handler: String,
    description: ByteArray,
): ByteArray {
    val media = box("mdia", box("hdlr", 0, 0, handler), box("minf", box("stbl", box("stsd", 0, 1, description))))
    return box("trak", box("tkhd", 0, 0, 0, id), media)
}

private fun videoEntry(
    type: String,
    config: ByteArray,
) = box(type, ByteArray(78), config)

private val AVC = videoEntry("avc1", box("avcC", byteArrayOf(1, 0x64, 0, 0x28)))
private val AAC = box(
    "mp4a",
    ByteArray(28),
    box("esds", 0, byteArrayOf(3, 22, 0, 0, 0, 4, 17) + ByteArray(13) + byteArrayOf(5, 2, 0x12, 0x10)),
)

/** What a stream of [createMp4Segment] starts with. */
internal fun createMp4Header(
    video: ByteArray = AVC,
    audio: ByteArray = AAC,
): ByteArray =
    box("ftyp", "isom", 0) + box(
        "moov",
        box("mvhd", 0),
        track(VIDEO_ID, "vide", video),
        track(AUDIO_ID, "soun", audio),
        box("mvex", box("trex", 0, VIDEO_ID), box("trex", 0, AUDIO_ID)),
    )

/** Has the same boxes as those of ffmpeg, [video] and [audio] can be any text. */
internal fun createMp4Segment(
    video: String,
    audio: String,
): ByteArray {
    fun fragment(size: Int) =
        box(
            "moof",
            box("mfhd", 0, 1),
            // Two samples with their own duration and size.
            box(
                "traf",
                box("tfhd", 0x20000, VIDEO_ID),
                box("trun", 0x301, 2, size + 8, 40, 1, 40, video.length - 1),
            ),
            // All samples have the same size.
            box(
                "traf",
                box("tfhd", 0x20038, AUDIO_ID, 1024, 1, 0),
                box("trun", 0x5, audio.length, size + 8 + video.length, 0),
            ),
        )
    return box("sidx", 0) + fragment(fragment(0).size) + box("mdat", video, audio)
}

class Mp4TracksTest :
    FunSpec({
        val dir = tempdir().toPath()

        fun fileOf(content: ByteArray): Path = dir.resolve("segment.mp4").apply { writeBytes(content) }

        fun extract(
            content: ByteArray,
            trackId: Int,
        ): ByteArray {
            val output = ByteArrayOutputStream()
            val track = readSegmentTrack(fileOf(content), trackId)
            track.writeTo(output)
            output.size().toLong() shouldBe track.size
            return output.toByteArray()
        }

        fun ByteArray.asText() = toString(Charsets.ISO_8859_1)

        test("a header is kept for one track") {
            val header = Mp4Header(createMp4Header())
            header.findTrackId(TrackKind.VIDEO) shouldBe VIDEO_ID
            header.findTrackId(TrackKind.AUDIO) shouldBe AUDIO_ID
            val video = header.keepTrack(TrackKind.VIDEO).shouldNotBeNull()
            video.asText().run {
                this shouldContain "avc1"
                this shouldNotContain "mp4a"
                split("trex").size shouldBe 2
            }
            ByteBuffer.wrap(video).run { getInt(0) + getInt(getInt(0)) } shouldBe video.size
            Mp4Header(video).run {
                findTrackId(TrackKind.VIDEO) shouldBe VIDEO_ID
                keepTrack(TrackKind.AUDIO).shouldBeNull()
            }
        }

        test("codecs are named as players expect it") {
            fun nameOf(entry: ByteArray) = Mp4Header(createMp4Header(video = entry)).findCodec(TrackKind.VIDEO)
            Mp4Header(createMp4Header()).run {
                findCodec(TrackKind.VIDEO) shouldBe "avc1.640028"
                findCodec(TrackKind.AUDIO) shouldBe "mp4a.40.2"
            }
            // Main 10 of level 5.0
            val hevc = byteArrayOf(1, 2, 0x20, 0, 0, 0, 0x90.toByte(), 0, 0, 0, 0, 0, 150.toByte())
            nameOf(videoEntry("hvc1", box("hvcC", hevc))) shouldBe "hvc1.2.4.L150.90"
            nameOf(videoEntry("av01", box("av1C", byteArrayOf(0x81.toByte(), 8, 0x4C, 0)))) shouldBe "av01.0.08M.10"
            nameOf(videoEntry("vp09", box("vpcC", 0x1000000, byteArrayOf(2, 41, 0xA2.toByte())))) shouldBe "vp09.02.41.10"
            nameOf(videoEntry("mp4v", box("esds", 0))).shouldBeNull()

            fun audioName(type: String) = Mp4Header(createMp4Header(audio = box(type, ByteArray(28)))).findCodec(TrackKind.AUDIO)
            listOf("Opus", "ac-3", "ec-3").map(::audioName) shouldBe listOf("opus", "ac-3", "ec-3")
        }

        test("a segment is kept for one track") {
            val segment = createMp4Segment("VIDEO", "audio")
            val video = extract(segment, VIDEO_ID)
            video.asText() shouldEndWith "mdatVIDEO"
            video.asText().split("traf").size shouldBe 2
            val audio = extract(segment, AUDIO_ID)
            audio.asText() shouldEndWith "mdataudio"
            // The result refers to its own media.
            extract(video, VIDEO_ID) shouldBe video
            extract(audio, AUDIO_ID) shouldBe audio
            extract(video, AUDIO_ID).size shouldBe 0
        }

        test("a segment with several fragments") {
            val segment = createMp4Segment("first", "one") + createMp4Segment("second", "two")
            extract(segment, AUDIO_ID) shouldBe
                extract(createMp4Segment("first", "one"), AUDIO_ID) + extract(createMp4Segment("second", "two"), AUDIO_ID)
        }

        test("incomplete files are refused") {
            val segment = createMp4Segment("VIDEO", "audio")
            listOf(segment.copyOf(segment.size - 1), segment.copyOf(40), "text".repeat(10).toByteArray()).forEach {
                shouldThrow<IOException> { extract(it, VIDEO_ID) }
            }
            shouldThrow<IOException> { readMp4Header(fileOf(ByteArray(20))) }
        }
    })
