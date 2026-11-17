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
package anystream.service.stream.subtitle

import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.KillableFFmpeg
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@EnabledIf(FFmpegInstalled::class)
class SubtitleExtractorTest :
    FunSpec({
        val dir = tempdir().toPath()
        val runs = AtomicInteger()
        val cache = dir.resolve("cache")
        val extractor = SubtitleExtractor(cache) {
            runs.incrementAndGet()
            KillableFFmpeg(FFMPEG_DIR!!.resolve("ffmpeg"))
        }
        afterSpec { extractor.close() }

        fun runFFmpeg(vararg arguments: String) {
            val process = ProcessBuilder("$FFMPEG_DIR/ffmpeg", "-y", "-loglevel", "error", *arguments)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }

        /** Map every one of [subtitles] to a track, [options] are for the output. */
        fun createVideo(
            name: String,
            subtitles: List<Path>,
            vararg options: String,
        ): Path {
            val file = dir.resolve(name)
            runFFmpeg(
                *"-f lavfi -i testsrc2=s=64x36:r=5:d=3".split(" ").toTypedArray(),
                *subtitles.flatMap { listOf("-i", it.toString()) }.toTypedArray(),
                *(0..subtitles.size).flatMap { listOf("-map", it.toString()) }.toTypedArray(),
                *options,
                file.toString(),
            )
            return file
        }

        fun createSrt(
            name: String,
            text: String,
            charset: Charset = Charsets.UTF_8,
        ): Path = dir.resolve(name).apply { writeBytes("1\n00:00:01,000 --> 00:00:02,000\n$text\n".toByteArray(charset)) }

        fun createAss(
            name: String,
            vararg texts: String,
        ): Path =
            dir.resolve(name).apply {
                writeText(
                    "[Script Info]\nScriptType: v4.00+\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, " +
                        "MarginV, Effect, Text\n" +
                        texts.joinToString("") { "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,$it\n" },
                )
            }

        fun createHello(text: String): Path {
            val source = createSrt("source.srt", "<i>$text</i>")
            return createVideo(
                "video.mkv",
                listOf(source, source),
                *"-c:s:0 srt -c:s:1 ass -metadata:s:s:0 language=ger -disposition:s:0 forced -metadata:s:s:1 title=SDH"
                    .split(" ")
                    .toTypedArray(),
            )
        }

        fun probe(file: Path) =
            findEmbeddedSubtitles(
                FFprobe
                    .atPath(FFMPEG_DIR)
                    .setInput(file)
                    .setShowStreams(true)
                    .execute()
                    .streams,
            )

        fun fileStart(file: Path) =
            FFprobe
                .atPath(FFMPEG_DIR)
                .setInput(file)
                .setShowFormat(true)
                .execute()
                .format.startTime
                .toDouble()
                .seconds

        test("all text subtitles of a file are extracted once") {
            val file = createHello("Hello")
            val tracks = probe(file)
            tracks.map { listOf(it.id, it.codec, it.language, it.isForced, it.isHearingImpaired) } shouldBe listOf(
                listOf("embedded-1", "subrip", "deu", true, false),
                listOf("embedded-2", "ass", null, false, true),
            )
            runs.set(0)
            val cues = coroutineScope {
                List(4) { async { extractor.readEmbedded(file, tracks[it % 2], tracks, ZERO) } }.awaitAll()
            }
            cues.forEach { it.single().run { Triple(start, end, text) } shouldBe Triple(1.seconds, 2.seconds, "<i>Hello</i>") }
            runs.get() shouldBe 1

            createHello("Changed")
            extractor.readEmbedded(file, tracks[0], tracks, ZERO).single().text shouldBe "<i>Changed</i>"
            runs.get() shouldBe 2
            cache
                .listDirectoryEntries()
                .single()
                .listDirectoryEntries()
                .size shouldBe 1
        }

        test("tags of embedded tracks are understood") {
            val source = createSrt("tags.srt", "Hi")
            val file = createVideo(
                "tags.mkv",
                List(4) { source },
                *"-c:s copy -metadata:s:s:0 language=pt-BR -metadata:s:s:3 language=fil -disposition:s:3 comment"
                    .split(" ")
                    .toTypedArray(),
                "-metadata:s:s:0",
                "title=Signs & Songs",
                "-metadata:s:s:1",
                "title=Full, with signs",
                "-metadata:s:s:1",
                "language=en\",URI=\"http://host/x",
                "-metadata:s:s:2",
                "title=Director's Commentary",
            )
            probe(file).map { listOf(it.language, it.isForced, it.isCommentary) } shouldBe listOf(
                listOf("por", true, false),
                listOf(null, false, false),
                listOf(null, false, true),
                listOf("fil", false, true),
            )
        }

        test("embedded text is read as it was written") {
            val file = createVideo(
                "text.mkv",
                listOf(
                    createSrt("text.srt", "I <3 you & me <b>x</b>"),
                    createAss("text.ass", """{\p1}m 0 0 l 100 0 100 100{\p0}""", """{\an8}Top & <3\N\Nafter blank"""),
                    createSrt("latin.srt", "Привет", charset("windows-1251")),
                    dir.resolve("text.vtt").apply { writeText("WEBVTT\n\n00:01.000 --> 00:02.000 line:0\na &amp; b\n") },
                ),
                *"-c:s copy -metadata:s:s:2 language=rus".split(" ").toTypedArray(),
            )
            val tracks = probe(file)
            tracks.map { extractor.readEmbedded(file, it, tracks, ZERO).single() }.map { it.text to it.settings } shouldBe listOf(
                "I &lt;3 you &amp; me <b>x</b>" to "",
                "Top &amp; &lt;3\nafter blank" to "line:0",
                "Привет" to "",
                "a &amp; b" to "line:0",
            )
        }

        test("a damaged track doesn't affect the others") {
            val file = createVideo(
                "damaged.mp4",
                listOf(createSrt("good.srt", "I <3 you\n\n& me"), createSrt("damaged.srt", "damaged é")),
                "-c:s",
                "mov_text",
            )
            val content = String(file.readBytes(), Charsets.ISO_8859_1)
            file.writeBytes(content.replace("damaged \u00C3\u00A9", "damaged \u00E9\u00E9").toByteArray(Charsets.ISO_8859_1))
            val tracks = probe(file)
            extractor.readEmbedded(file, tracks[0], tracks, ZERO).single().text shouldBe "I &lt;3 you\n&amp; me"
            extractor.readEmbedded(file, tracks[1], tracks, ZERO).shouldBeEmpty()
        }

        test("times are relative to the start of the file") {
            val file = createVideo(
                "late.mkv",
                listOf(createSrt("late.srt", "Late")),
                *"-c:s copy -output_ts_offset 7".split(" ").toTypedArray(),
            )
            val tracks = probe(file)
            extractor.readEmbedded(file, tracks[0], tracks, fileStart(file)).single().start shouldBe 1.seconds
        }

        test("a cue before the start of the file doesn't move the others") {
            val source = dir.resolve("early.srt").apply {
                writeText("1\n00:00:01,000 --> 00:00:01,500\nEarly\n\n2\n00:00:06,000 --> 00:00:07,000\nLater\n")
            }
            val file = createVideo("early.mkv", listOf(source), "-c:s", "copy")
            val tracks = probe(file)
            extractor.readEmbedded(file, tracks[0], tracks, fileStart = 2.seconds) shouldBe
                listOf(SubtitleCue(4.seconds, 5.seconds, "Later"))
        }

        test("ASS events are written before the window ends") {
            val file = createVideo(
                "slow.mkv",
                listOf(
                    dir.resolve("slow.ass").apply {
                        val head = createAss("head.ass").readText()
                        writeText(head + (10..59).joinToString("") { "Dialogue: 0,0:$it:00.00,0:$it:01.00,Default,,0,0,0,,$it\n" })
                    },
                ),
                "-c:s",
                "copy",
            )
            extractor.readWindow(file, probe(file).single(), 40.minutes, fileStart(file)).map { it.text } shouldBe (40..54).map { "$it" }
        }

        test("a window is read without the rest of the file") {
            val texts = (0..59).joinToString("\n") { minute ->
                "%d\n%02d:%02d:01,000 --> %02d:%02d:03,000\n%d\n".format(
                    minute + 1,
                    minute / 60,
                    minute % 60,
                    minute / 60,
                    minute % 60,
                    minute,
                )
            }
            val source = dir.resolve("long.srt").apply { writeText(texts) }
            // Files made by some recorders don't start at zero.
            listOf("mkv" to "srt", "mp4" to "mov_text").forEach { (extension, codec) ->
                listOf(0, 7).forEach { offset ->
                    val file = createVideo("long.$extension", listOf(source), "-c:s", codec, "-output_ts_offset", "$offset")
                    val track = probe(file).single()
                    runs.set(0)
                    val cues = extractor.readWindow(file, track, 30.minutes + 2.seconds, fileStart(file))
                    cues.first().run { start to text } shouldBe (30.minutes + 1.seconds to "30")
                    cues.last().text shouldBe "44"
                    cues.size shouldBe 15
                    extractor.readWindow(file, track, 5.hours, fileStart(file)).shouldBeEmpty()
                    runs.get() shouldBe 2
                }
            }
        }

        test("a failed extraction is only repeated after a while") {
            val file = dir.resolve("broken.mkv").apply { writeText("not a video") }
            val track = SubtitleTrack("embedded-1", "subrip")
            val attempts = AtomicInteger()
            val impatient = SubtitleExtractor(cache, retryDelay = 2.seconds) {
                attempts.incrementAndGet()
                KillableFFmpeg(FFMPEG_DIR!!.resolve("ffmpeg"))
            }
            try {
                repeat(3) { shouldThrowAny { impatient.readEmbedded(file, track, listOf(track), ZERO) } }
                attempts.get() shouldBe 1
                eventually(10.seconds) {
                    shouldThrowAny { impatient.readEmbedded(file, track, listOf(track), ZERO) }
                    attempts.get() shouldBe 2
                }
            } finally {
                impatient.close()
            }
        }

        test("files next to the video are read in their own format") {
            val srt = createSrt("a.srt", "Привет", charset("windows-1251"))
            extractor.readExternal(srt, "rus", null).single().text shouldBe "Привет"
            val ass = createAss("a.ass", "Styled\\Ntext")
            extractor.readExternal(ass, null, null).single().text shouldBe "Styled\ntext"
        }

        test("MicroDVD follows the frame rate of the video and is converted once") {
            val file = dir.resolve("frames.sub")
            file.writeText("{25}{50}{y:i}one|two\n{100}{150}{P:0}x < y\n{1000}{1050}é\n{180000}{180050}late\n", Charsets.ISO_8859_1)
            runs.set(0)
            repeat(2) {
                val cues = extractor.readExternal(file, "fra", 25.0)
                cues.map(SubtitleCue::text) shouldBe listOf("<i>one</i>\ntwo", "x &lt; y", "é", "late")
                cues.last().start shouldBe 2.hours
            }
            runs.get() shouldBe 1
        }

        test("other formats with the extension of MicroDVD are read too") {
            val file = dir.resolve("viewer.sub")
            file.writeText("[INFORMATION]\n[END INFORMATION]\n[SUBTITLE]\n00:00:01.00,00:00:02.00\nHi[br]there\n\n")
            extractor.readExternal(file, null, 25.0).single() shouldBe SubtitleCue(1.seconds, 2.seconds, "Hi\nthere")
        }

        test("files that are too large for a subtitle are not read") {
            val file = dir.resolve("large.srt")
            RandomAccessFile(file.toFile(), "rw").use { it.setLength(100L * 1024 * 1024) }
            shouldThrow<IllegalArgumentException> { extractor.readExternal(file, null, null) }
        }
    })
