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

import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.nio.file.Path

@EnabledIf(FFmpegInstalled::class)
class EncoderDetectorTest :
    FunSpec({
        val dir = tempdir().toPath()
        val detector = EncoderDetector(FFMPEG_DIR!!.resolve("ffmpeg"))

        fun run(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return output
        }

        test("every detected encoder only has the forced keyframes") {
            val encoders = detector.findEncoders()
            encoders shouldContain VideoEncoder.SOFTWARE
            encoders.forEach { encoder ->
                val file = dir.resolve("${encoder.name}.ts")
                val input = listOf("-f", "lavfi", "-i", "testsrc2=s=640x360:r=24000/1001:d=14")
                run(
                    "$FFMPEG_DIR/ffmpeg",
                    "-loglevel",
                    "error",
                    *(encoder.globalArguments + input + listOf("-vf", encoder.inputFilter)).toTypedArray(),
                    *encoder.arguments(2_000_000).toTypedArray(),
                    "-force_key_frames",
                    "expr:gte(t,n_forced*6)",
                    file.toString(),
                )
                val keyframes = run(
                    "$FFMPEG_DIR/ffprobe",
                    *"-v error -select_streams v -skip_frame nokey -show_entries frame=pts_time -of csv=p=0 $file"
                        .split(" ")
                        .toTypedArray(),
                ).lines().mapNotNull { it.trimEnd(',').toDoubleOrNull() }
                withClue("$encoder: $keyframes") {
                    keyframes.size shouldBe 3
                    keyframes.map { it - keyframes.first() }.zip(listOf(0.0, 6.0, 12.0)).forEach { (actual, expected) ->
                        actual shouldBe (expected plusOrMinus 0.05)
                    }
                }
            }
        }

        test("nothing but software encoding is assumed without ffmpeg") {
            val missing = EncoderDetector(Path.of("missing", "ffmpeg"))
            missing.findEncoders() shouldBe listOf(VideoEncoder.SOFTWARE)
            missing.findToneMapper() shouldBe null
        }

        test("tone mapping keeps details in highlights") {
            val toneMapper = detector.findToneMapper() ?: return@test

            /** The luma of a grey PQ [signal] between 0 and 1. */
            fun map(signal: Double): Double {
                val luma = (64 + signal * 876).toInt()
                val output = run(
                    "$FFMPEG_DIR/ffmpeg",
                    "-loglevel",
                    "error",
                    "-f",
                    "lavfi",
                    "-i",
                    "color=black:s=64x64:d=0.1,format=yuv420p10le,geq=lum=$luma:cb=512:cr=512," +
                        "setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc:range=tv",
                    "-vf",
                    "${toneMapper.filter},signalstats,metadata=print:file=-",
                    "-frames:v",
                    "1",
                    "-f",
                    "null",
                    "-",
                )
                return (
                    output
                        .substringAfter("YAVG=")
                        .lines()
                        .first()
                        .toDouble() - 16
                ) / 219
            }
            // 100, 400 and 1000 nits
            val (white, bright, highlight) = listOf(0.508, 0.652, 0.752).map(::map)
            withClue("$toneMapper: $white $bright $highlight") {
                white shouldBeGreaterThan 0.45
                bright shouldBeGreaterThan white
                highlight shouldBeGreaterThan bright
                highlight shouldBeLessThan 0.99
            }
        }
    })
