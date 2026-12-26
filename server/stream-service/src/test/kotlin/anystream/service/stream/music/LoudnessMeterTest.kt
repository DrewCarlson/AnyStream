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
package anystream.service.stream.music

import anystream.models.TrackLoudness
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.markers.createMusic
import anystream.service.stream.markers.encodeAudio
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.io.path.writeText

class LoudnessParserTest :
    FunSpec({
        test("the summary of ffmpeg becomes a gain and a peak") {
            val summary =
                """
                [Parsed_ebur128_0 @ 0x1] Summary:

                  Integrated loudness:
                    I:          -9.5 LUFS
                    Threshold: -19.9 LUFS

                  Loudness range:
                    LRA:         4.0 LU

                  True peak:
                    Peak:        0.0 dBFS
                """.trimIndent()
            parseLoudness(summary.lineSequence()) shouldBe TrackLoudness(trackGain = -8.5, trackPeak = 1.0)
            parseLoudness(sequenceOf("    I:         -70.0 LUFS", "    Peak:       -inf dBFS")) shouldBe TrackLoudness()
            parseLoudness(emptySequence()) shouldBe TrackLoudness()
        }

        test("ReplayGain and R128 tags are understood") {
            val replayGain = mapOf(
                "replaygain_track_gain" to "-7.89 dB",
                "replaygain_track_peak" to "0.988",
                "replaygain_album_gain" to "+1.5 dB",
                "replaygain_album_peak" to "1.01",
            )
            findTaggedLoudness(replayGain) shouldBe TrackLoudness(-7.89, 0.988, 1.5, 1.01)
            // They are made for another loudness.
            findTaggedLoudness(mapOf("r128_track_gain" to "-512", "r128_album_gain" to "256")) shouldBe
                TrackLoudness(trackGain = 3.0, albumGain = 6.0)
            findTaggedLoudness(mapOf("replaygain_track_gain" to "loud")) shouldBe TrackLoudness()
            val broken = mapOf(
                "replaygain_track_gain" to "9".repeat(400),
                "replaygain_track_peak" to "-1",
                "replaygain_album_gain" to "-900 dB",
            )
            findTaggedLoudness(broken) shouldBe TrackLoudness()
            findTaggedLoudness(mapOf("replaygain_track_gain" to "-.5 dB")) shouldBe TrackLoudness(-0.5)
        }

        test("the tags of the file and of its stream are read") {
            val output = """{"streams":[{"side_data_list":[{}],"tags":{"R128_TRACK_GAIN":"-512"}}],"format":{"tags":{"Title":"a"}}}"""
            parseAudioTags(output) shouldBe mapOf("r128_track_gain" to "-512", "title" to "a")
            parseAudioTags("") shouldBe emptyMap()
        }
    })

@EnabledIf(FFmpegInstalled::class)
class LoudnessMeterTest :
    FunSpec({
        val dir = tempdir().toPath()
        val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")
        val meter = LoudnessMeter(ffmpeg)
        val music = listOf(createMusic(seed = 1, length = 5.0))

        test("a quieter file has a higher gain and a lower peak") {
            val loud = meter.measure(encodeAudio(ffmpeg, dir.resolve("loud.flac"), music, "-af volume=-12dB -c:a flac"))
            val quiet = meter.measure(encodeAudio(ffmpeg, dir.resolve("quiet.flac"), music, "-af volume=-24dB -c:a flac"))
            quiet.trackGain.shouldNotBeNull() shouldBe (loud.trackGain.shouldNotBeNull() + 12 plusOrMinus 0.3)
            quiet.trackPeak.shouldNotBeNull() shouldBe (loud.trackPeak.shouldNotBeNull() / 4 plusOrMinus 0.03)
        }

        test("a file with tags isn't measured") {
            val options = "-metadata REPLAYGAIN_TRACK_GAIN=-3.2 -metadata REPLAYGAIN_TRACK_PEAK=0.5"
            meter.measure(encodeAudio(ffmpeg, dir.resolve("tagged.mp3"), music, options)) shouldBe TrackLoudness(-3.2, 0.5)
        }

        test("silent files have no gain, and broken ones fail") {
            val silent = encodeAudio(ffmpeg, dir.resolve("silent.flac"), listOf(FloatArray(100_000)), "-c:a flac")
            meter.measure(silent) shouldBe TrackLoudness()
            val broken = dir.resolve("broken.mp3").apply { writeText("nothing") }
            shouldThrow<LoudnessException> { meter.measure(broken) }.known shouldBe TrackLoudness()
        }
    })
