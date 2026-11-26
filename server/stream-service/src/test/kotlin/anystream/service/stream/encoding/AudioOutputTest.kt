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
package anystream.service.stream.encoding

import anystream.models.AudioFormat
import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.MediaLinkId
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSessionId
import anystream.models.VideoQuality
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.choosePlayback
import anystream.service.stream.createSegmentEncoder
import anystream.service.stream.createStreamPlan
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun client(
    outputChannels: Int?,
    maxChannels: Int? = null,
) = ClientCapabilities(
    hls = listOf(PlayableFormat(setOf("ts"), audio = listOf(AudioFormat("aac", maxChannels)))),
    outputChannels = outputChannels,
)

private val RECEIVER = client(outputChannels = 8)

class AudioOutputTest :
    FunSpec({
        fun choose(
            channels: Int?,
            capabilities: ClientCapabilities = RECEIVER,
            mode: AudioMode? = null,
            quality: Int? = null,
            ceiling: Int? = null,
            failed: PlaybackMethod? = null,
        ) = choosePlayback(
            info = MediaInfo(setOf("matroska"), 1.minutes, null, MediaInfo.AudioTrack(0, "dts", channels = channels)),
            capabilities = capabilities,
            failedMethod = failed,
            quality = quality?.let { VideoQuality(720, it) },
            ceiling = ceiling,
            audioMode = mode,
        ).audioOutput

        fun AudioOutput.format() = channels to bitrate

        test("surround sound is kept where it can be heard") {
            val surround = 6 to 384_000
            val stereo = 2 to 192_000
            val lowStereo = 2 to 128_000
            listOf(
                choose(6) to surround,
                choose(8) to surround,
                // Speech stays in the center.
                choose(3) to surround,
                choose(2) to stereo,
                choose(1) to stereo,
                choose(null) to stereo,
                choose(6, client(outputChannels = 6, maxChannels = 6)) to surround,
                choose(6, client(outputChannels = null)) to stereo,
                choose(6, client(outputChannels = 2)) to stereo,
                choose(6, client(outputChannels = 4)) to stereo,
                choose(6, client(outputChannels = 8, maxChannels = 2)) to stereo,
                choose(6, ClientCapabilities(outputChannels = 8)) to stereo,
                choose(6, quality = 3_000_000) to surround,
                choose(6, quality = 2_999_999) to lowStereo,
                choose(2, quality = 700_000) to lowStereo,
                choose(6, ceiling = 1_500_000) to lowStereo,
                choose(6, failed = PlaybackMethod.DIRECT) to surround,
                choose(6, failed = PlaybackMethod.HLS_PARTIAL) to stereo,
                choose(6, mode = AudioMode.NIGHT) to surround,
            ).forEachIndexed { i, (output, expected) -> withClue("Case $i") { output.format() shouldBe expected } }
        }

        test("only sound that changes is filtered") {
            choose(2).filters.shouldBeEmpty()
            choose(null).filters.shouldBeEmpty()

            fun names(output: AudioOutput) = output.filters.map { it.substringBefore('=') }
            names(choose(6)) shouldBe listOf("aformat")
            names(choose(8)) shouldBe listOf("aformat", "alimiter")
            names(choose(6, client(2))) shouldBe listOf("aformat", "pan", "alimiter")
            names(choose(2, mode = AudioMode.NIGHT)) shouldBe listOf("acompressor", "alimiter")
            names(choose(6, mode = AudioMode.NIGHT)) shouldBe listOf("aformat", "pan", "acompressor", "alimiter")
        }
    })

/** Measures what is encoded from real files. */
@EnabledIf(FFmpegInstalled::class)
class AudioEncodingTest :
    FunSpec({
        val dir = tempdir().toPath()
        val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }

        fun run(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return output
        }

        /** Every channel gets a tone, those with the same name on both sides get the same one. */
        fun createFile(
            name: String,
            layout: String,
            level: (channel: String) -> String,
            vararg options: String,
        ): String {
            val channels = when (layout) {
                "3.0" -> listOf("FL", "FR", "FC")
                "7.1" -> listOf("FL", "FR", "FC", "LFE", "BL", "BR", "SL", "SR")
                "stereo" -> listOf("FL", "FR")
                else -> listOf("FL", "FR", "FC", "LFE", "SL", "SR")
            }
            val tones = channels.joinToString("|") { "${level(it)}*sin(2*PI*t*${if (it == "FC") 1000 else 300})" }
            val file = dir.resolve(name).toString()
            val source = "aevalsrc=$tones:c=$layout:s=48000:d=12"
            val command = arrayOf("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", source, *options, file)
            // The DTS encoder of ffmpeg 8.1 crashes now and then, which only these files need.
            repeat(4) { if (runCatching { run(*command) }.isSuccess) return file }
            run(*command)
            return file
        }

        fun measure(
            file: String,
            filters: String,
            value: String,
        ): Double =
            run("$FFMPEG_DIR/ffmpeg", "-hide_banner", "-i", file, "-af", "$filters,astats=measure_perchannel=none", "-f", "null", "-")
                .lines()
                .last { "$value dB:" in it }
                .substringAfter("dB: ")
                .toDouble()

        /** Speech is the tone in the center, everything else the lower one. */
        fun speech(
            file: String,
            channels: String = "anull",
        ) = measure(file, "$channels,highpass=600:p=2,highpass=600:p=2,highpass=600:p=2", "RMS level")

        fun effects(file: String) = measure(file, "lowpass=500:p=2,lowpass=500:p=2,lowpass=500:p=2", "RMS level")

        /** Encodes [file] like for a player and returns the first segment. */
        suspend fun encode(
            file: String,
            capabilities: ClientCapabilities,
            mode: AudioMode? = null,
        ): String {
            val path = dir.fileSystem.getPath(file)
            val info = probe.probeFile(path).shouldNotBeNull()
            val plan = createStreamPlan(info, capabilities, 12.seconds, audioMode = mode) { null }
            plan.copyAudio shouldBe false
            val manager = TranscodeSessionManager(createSegmentEncoder(VideoEncoder.SOFTWARE))
            val id = PlaybackSessionId("session")
            manager.startSession(id, MediaLinkId("link"), path, dir.resolve("out"), plan, ZERO)
            val segment = manager.getFilePathForSegment(id, "link-0.ts").shouldNotBeNull()
            val copy = "$file-$mode-${plan.audioOutput.channels}.ts"
            segment.toFile().copyTo(dir.fileSystem.getPath(copy).toFile(), overwrite = true)
            manager.stopAll()
            return copy
        }

        fun describe(file: String) =
            run(
                "$FFMPEG_DIR/ffprobe",
                "-loglevel",
                "error",
                "-show_entries",
                "stream=codec_name,channels,channel_layout",
                "-of",
                "csv=p=0",
                file,
            ).lines()
                .first()
                .trim(',')

        val stereo = client(outputChannels = 2)
        val formats = listOf(
            // Its center and surrounds are quieter than usual, which ffmpeg applies when it mixes the channels.
            Triple("ac3.mkv", "5.1(side)", arrayOf("-c:a", "ac3", "-center_mixlev", "0.5")),
            Triple("dts.mkv", "5.1(side)", arrayOf("-c:a", "dca", "-strict", "-2")),
            Triple("truehd.mkv", "5.1(side)", arrayOf("-c:a", "truehd", "-strict", "-2")),
            Triple("pcm.mkv", "7.1", arrayOf("-c:a", "pcm_s16le")),
            Triple("flac.mkv", "3.0", arrayOf("-c:a", "flac")),
        )

        test("speech is louder than in a plain mix, and effects are quieter") {
            formats.forEach { (name, layout, options) ->
                withClue(name) {
                    val file = createFile(name, layout, { "0.1" }, *options)
                    val plain = "$file-plain.ts"
                    run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", "-i", file, "-ac", "2", "-c:a", "aac", "-b:a", "192k", plain)
                    val mixed = encode(file, stereo)
                    describe(mixed) shouldBe "aac,2,stereo"
                    // The full level of the center.
                    speech(mixed) shouldBe (speech(file, "pan=stereo|FL=FC|FR=FC") plusOrMinus 0.7)
                    (speech(mixed) - speech(plain)) shouldBeGreaterThan 2.5
                    (effects(plain) - effects(mixed)) shouldBeGreaterThan 1.5
                }
            }
        }

        test("surround sound keeps its channels and levels") {
            formats.forEach { (name, layout, options) ->
                withClue(name) {
                    val file = createFile(name, layout, { "0.1" }, *options)
                    val encoded = encode(file, RECEIVER)
                    // Players don't know the variant with side speakers.
                    describe(encoded) shouldBe "aac,6,5.1"
                    measure(encoded, "pan=mono|c0=FC", "RMS level") shouldBe (-23.0 plusOrMinus 0.7)
                    measure(encoded, "pan=mono|c0=FL", "RMS level") shouldBe (-23.0 plusOrMinus 0.7)
                }
            }
        }

        test("loud mixes don't distort") {
            val file = createFile("loud.mkv", "7.1", { "0.95" }, "-c:a", "pcm_s16le")
            listOf(stereo, RECEIVER).forEach { capabilities ->
                listOf(null, AudioMode.NIGHT).forEach { mode ->
                    withClue("${capabilities.outputChannels} $mode") {
                        measure(encode(file, capabilities, mode), "anull", "Peak level") shouldBeLessThan 0.0
                    }
                }
            }
        }

        test("night mode brings quiet and loud parts closer together") {
            // Six quiet seconds, then loud ones.
            val level = { channel: String -> if (channel == "FC") "0.05" else "0.9*gte(t\\,6)" }
            listOf("5.1(side)" to stereo, "5.1(side)" to RECEIVER, "stereo" to stereo).forEach { (layout, capabilities) ->
                withClue("$layout for ${capabilities.outputChannels}") {
                    val quiet = if (layout == "stereo") { _: String -> "(0.05+0.85*gte(t\\,6))" } else level
                    val file = createFile("night-$layout.mkv", layout, quiet, "-c:a", "pcm_s24le")

                    fun range(file: String) = measure(file, "atrim=8:11", "RMS level") - measure(file, "atrim=2:5", "RMS level")
                    val usual = encode(file, capabilities)
                    val night = encode(file, capabilities, AudioMode.NIGHT)
                    (range(usual) - range(night)) shouldBeGreaterThan 9.0
                    val louder = measure(night, "atrim=2:5", "RMS level") - measure(usual, "atrim=2:5", "RMS level")
                    louder shouldBeGreaterThan 8.0
                }
            }
        }
    })
