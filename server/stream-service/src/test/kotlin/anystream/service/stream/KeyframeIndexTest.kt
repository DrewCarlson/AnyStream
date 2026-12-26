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

import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.readBytes
import kotlin.io.path.readLines
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.measureTime

/** Compares the index of real files with what ffprobe finds when it reads all of them. */
@EnabledIf(FFmpegInstalled::class)
class KeyframeIndexTest :
    FunSpec({
        val dir = tempdir().toPath()

        fun run(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return output
        }

        fun create(
            name: String,
            vararg options: String,
            length: Int = 30,
        ): Path {
            val file = dir.resolve(name)
            val inputs = arrayOf("-f", "lavfi", "-i", "testsrc2=s=160x96:r=24:d=$length", "-f", "lavfi", "-i", "sine=d=$length")
            run("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", *inputs, *options, "$file")
            return file
        }

        fun findAll(file: Path): List<Double> =
            run(
                "$FFMPEG_DIR/ffprobe",
                *arrayOf("-select_streams", "v", "-show_entries", "packet=pts_time,flags", "-of", "csv=p=0", "$file"),
            ).lines()
                .filter { ",K" in it }
                .map { it.substringBefore(',').toDouble() }
                .sorted()

        val h264 = arrayOf("-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "50", "-bf", "2", "-c:a", "aac")
        val formats = mapOf(
            "film.mkv" to setOf("matroska"),
            "sound-first.mkv" to setOf("matroska"),
            "film.mp4" to setOf("mp4"),
            "faststart.mp4" to setOf("mp4"),
            "delayed.mp4" to setOf("mp4"),
            "film.mov" to setOf("mp4"),
        )
        val options = mapOf(
            "sound-first.mkv" to arrayOf("-map", "1:a", "-map", "0:v"),
            "faststart.mp4" to arrayOf("-movflags", "+faststart"),
            "delayed.mp4" to arrayOf("-output_ts_offset", "1.5"),
        )
        formats.forEach { (name, format) ->
            test("the index of $name has the keyframes that are in the file") {
                val file = create(name, *h264, *options[name].orEmpty())
                val streamIndex = if (name == "sound-first.mkv") 1 else 0
                val index = readKeyframeIndex(file, format, streamIndex).shouldNotBeNull()
                val all = findAll(file)
                index shouldHaveSize all.size
                index.zip(all).forEach { (found, expected) -> found shouldBe (expected plusOrMinus 0.002) }
                // The sound isn't a video.
                readKeyframeIndex(file, format, 1 - streamIndex).shouldBeNull()
            }
        }

        test("files without an index that is known") {
            val fragmented = create("fragmented.mp4", *h264, "-movflags", "+frag_keyframe+empty_moov")
            readKeyframeIndex(fragmented, setOf("mp4"), 0).shouldBeNull()
            val live = create("live.mkv", *h264, "-live", "1")
            readKeyframeIndex(live, setOf("matroska"), 0).shouldBeNull()
            val empty = dir.resolve("empty.mkv").apply { writeBytes(ByteArray(0)) }
            readKeyframeIndex(empty, setOf("matroska"), 0).shouldBeNull()
        }

        test("damaged files are no error") {
            listOf("matroska" to "whole.mkv", "mp4" to "whole.mp4").forEach { (format, name) ->
                val bytes = create(name, *h264, length = 6).readBytes()
                val damaged = dir.resolve("damaged")
                val random = Random(1)
                repeat(300) {
                    val copy = bytes.copyOf(random.nextInt(bytes.size))
                    repeat(20) { if (copy.isNotEmpty()) copy[random.nextInt(minOf(copy.size, 4_000))] = random.nextInt().toByte() }
                    damaged.writeBytes(copy)
                    readKeyframeIndex(damaged, setOf(format), 0)
                }
            }
        }

        listOf("start.mkv", "start.mp4").forEach { name ->
            test("only a few places of $name are read before it is played") {
                val log = dir.resolve("$name.log")
                val programs = Files.createDirectory(dir.resolve("$name-programs"))
                programs.resolve("ffprobe").apply {
                    writeText("#!/bin/sh\necho \"$@\" >> '$log'\nexec '$FFMPEG_DIR/ffprobe' \"$@\"\n")
                    setPosixFilePermissions(PosixFilePermissions.fromString("rwx------"))
                }
                val hevc = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "48", "-c:a", "ac3")
                // The sound ends some time before the video.
                val file = create(name, *hevc, "-af", "atrim=end=80", length = 90)
                val probe = MediaFileProbe { FFprobe.atPath(programs) }
                val info = probe.probeFile(file).shouldNotBeNull()
                val end = info.audio?.end.shouldNotBeNull()
                end.toDouble(SECONDS) shouldBe (80.0 plusOrMinus 0.1)
                val keyframes = probe.findKeyframes(file, info, 6.seconds).shouldNotBeNull()

                val queries = log.readLines()
                // The sound alone has no index, so ffprobe would read everything before it.
                queries.filter { "-select_streams 1" in it }.forEach { ("-read_intervals %+#1 " in "$it ") shouldBe true }
                queries.maxOf { query -> query.count { it == '#' } } shouldBe minOf(5, keyframes.size)
                // One near every position, like when they are searched in the file.
                val all = findAll(file).map { it.seconds - info.start }
                val expected = (0..<90 step 6)
                    .map { position ->
                        all.last { it <= position.seconds + 1.milliseconds || it == all.first() }
                    }.distinct()
                keyframes.map { it.inWholeMilliseconds } shouldBe expected.map { it.inWholeMilliseconds }
            }
        }

        /** Changes the type or content of the only box with [name]. */
        fun Path.patch(
            name: String,
            change: ByteArray.(start: Int) -> Unit,
        ) {
            val bytes = readBytes()
            val start = bytes.toString(Charsets.ISO_8859_1).indexOf(name)
            check(start > 0)
            bytes.change(start)
            writeBytes(bytes)
        }

        test("an mp4 file with other kinds of keyframes is searched") {
            val file = create("partial.mp4", *h264, "-an")
            // It has no other use for this box here.
            file.patch("stsc") { start -> "stps".forEachIndexed { index, char -> this[start + index] = char.code.toByte() } }
            readKeyframeIndex(file, setOf("mp4"), 0).shouldBeNull()
        }

        test("times that ffmpeg moves by a frame are corrected") {
            val options = arrayOf("-c:v", "libx264", "-pix_fmt", "yuv420p", "-g", "48", "-x264-params", "bframes=2:b-pyramid=0", "-an")
            val file = create("moved.mp4", *options)
            // The first frame is shown later than the start of the edit.
            file.patch("elst") { start -> (16..19).forEach { this[start + it] = 0 } }
            val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
            val info = probe.probeFile(file).shouldNotBeNull()
            val keyframes = probe.findKeyframes(file, info, 6.seconds).shouldNotBeNull()
            val all = findAll(file).map { it.seconds - info.start }
            keyframes.forEach { found -> all.minOf { (it - found).absoluteValue } shouldBeLessThan 3.milliseconds }
        }

        test("nobody waits long or twice for a file without an index") {
            val file = create("slow.mkv", *h264)
            // The only reference to the index.
            file.patch("\u001CS\u00BBk") { start -> this[start + 3] = 0 }
            readKeyframeIndex(file, setOf("matroska"), 0).shouldBeNull()
            val log = dir.resolve("slow.log").apply { writeText("") }
            val programs = Files.createDirectory(dir.resolve("slow-programs"))
            programs.resolve("ffprobe").apply {
                val delay = "case \"$*\" in *'%+#1,'*) echo search >> '$log'; sleep 2;; esac"
                writeText("#!/bin/sh\n$delay\nexec '$FFMPEG_DIR/ffprobe' \"$@\"\n")
                setPosixFilePermissions(PosixFilePermissions.fromString("rwx------"))
            }
            val probe = MediaFileProbe { FFprobe.atPath(programs) }.apply { searchTimeout = 300.milliseconds }
            val info = probe.probeFile(file).shouldNotBeNull()
            probe.findKeyframes(file, info, 6.seconds, mustFind = false).shouldBeNull()
            measureTime { probe.findKeyframes(file, info, 6.seconds, mustFind = false).shouldBeNull() } shouldBeLessThan 200.milliseconds
            // It is only searched once, and known afterwards.
            val keyframes = probe.findKeyframes(file, info, 6.seconds).shouldNotBeNull()
            probe.findKeyframes(file, info, 6.seconds, mustFind = false) shouldBe keyframes
            log.readLines() shouldHaveSize 1
        }

        test("players that start at the same time share the analysis") {
            val hevc = arrayOf("-c:v", "libx265", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "ac3")
            val file = create("shared.mkv", *hevc)
            val probe = MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }
            val infos = List(4) { async(IO) { probe.probeFile(file) } }.awaitAll()
            infos.forEach { info ->
                val end = info
                    .shouldNotBeNull()
                    .audio
                    ?.end
                    .shouldNotBeNull()
                end.toDouble(SECONDS) shouldBe (30.0 plusOrMinus 0.1)
            }
        }
    })
