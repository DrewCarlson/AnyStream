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
package anystream.service.stream.markers

import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MediaMarkerType.CREDITS
import anystream.models.MediaMarkerType.INTRO
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.encoding.hardware.FramePipeline
import anystream.service.stream.encoding.hardware.HardwareConversions
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val VIDEO = "-f lavfi -i color=black:s=64x36:r=5"
private const val X264 = "-c:v libx264 -preset ultrafast -shortest"

/** Creating the files takes most of the time. */
private suspend fun <T> Int.inParallel(create: suspend (index: Int) -> T): List<T> =
    coroutineScope { List(this@inParallel) { async(Dispatchers.Default) { create(it) } }.awaitAll() }

@EnabledIf(FFmpegInstalled::class)
class MarkerDetectorTest :
    FunSpec({
        val dir = tempdir().toPath()
        val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")
        val detector = MarkerDetector(ffmpeg, MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) })
        val theme = createMusic(seed = 1, length = 40.0)
        val ending = createMusic(seed = 2, length = 30.0)

        fun encode(
            name: String,
            audio: List<FloatArray>,
            options: String = "-c:a aac -b:a 128k",
        ) = encodeAudio(ffmpeg, dir.resolve(name), audio, options)

        suspend fun MarkerDetector.findMarkers(files: List<Path>): List<List<MediaMarker>> {
            val sounds = files.size.inParallel { EpisodeSound.fromByteArray(listen(files[it]).toByteArray()) }
            return sounds.map { compare(it, sounds - it) }
        }

        fun List<MediaMarker>.shouldBeAt(vararg expected: Pair<MediaMarkerType, ClosedRange<Double>>) {
            withClue(this) {
                map { it.type } shouldContainExactly expected.map { it.first }
                forEachIndexed { index, marker ->
                    val (start, end) = expected[index].second.run { start to endInclusive }
                    marker.start.toDouble(SECONDS) shouldBe (start plusOrMinus 0.5)
                    marker.end.toDouble(SECONDS) shouldBe (end plusOrMinus 0.5)
                }
            }
        }

        test("music that episodes share is found with other codecs, volumes and offsets") {
            val encodings = listOf(
                "-c:a aac -b:a 128k",
                "-af volume=-15dB -c:a ac3 -ac 6 -b:a 384k",
                "-af volume=4dB -c:a libopus -b:a 48k",
                "-af volume=-6dB -ar 44100 -c:a libmp3lame -b:a 96k",
            )
            val offsets = listOf(0.0, 12.345, 70.01, 33.3)
            val files = offsets.size.inParallel { index ->
                val offset = offsets[index]
                val seed = 10 * (index + 1)
                encode(
                    "it's [$index], 100%.mkv",
                    listOf(createSpeech(seed, offset), theme, createSpeech(seed + 1, 200.0), ending, createSpeech(seed + 2, 5.0 + index)),
                    encodings[index],
                )
            }
            detector.findMarkers(files).forEachIndexed { index, markers ->
                val offset = offsets[index]
                markers.shouldBeAt(INTRO to offset..offset + 40, CREDITS to offset + 240..offset + 270)
            }
        }

        test("episodes without common music have no markers") {
            // Other songs at the same place, and something short that all of them have.
            val logo = createMusic(seed = 3, length = 8.0)
            val files = 4.inParallel { index ->
                val seed = 100 * (index + 1)
                encode(
                    "other$index.mka",
                    listOf(logo, createSpeech(seed, 10.0), createMusic(seed, 40.0), createSpeech(seed + 1, 180.0), createSilence(20.0)) +
                        listOf(createMusic(seed + 2, 30.0), logo),
                )
            }
            detector.findMarkers(files).flatten().shouldBeEmpty()
        }

        test("one other episode with the same music is not enough") {
            val files = 4.inParallel { index ->
                val music = if (index < 2) theme else createMusic(index + 50, 40.0)
                encode("pair$index.mka", listOf(createSpeech(index + 200, 20.0 + index), music, createSpeech(index + 300, 200.0)))
            }
            detector.findMarkers(files).flatten().shouldBeEmpty()
        }

        test("music that only some episodes reuse in their story doesn't replace the intro") {
            val cue = createMusic(seed = 4, length = 40.0)
            val opening = createMusic(seed = 5, length = 25.0)

            suspend fun createSeason(episodes: Int) =
                episodes.inParallel { index ->
                    val seed = 600 + 10 * index
                    val scene = if (index in 1..3) cue else createSpeech(seed + 2, 40.0)
                    val story = listOf(createSpeech(seed, 115.0 + 8 * index), scene, createSpeech(seed + 1, 230.0))
                    encode("cue$episodes-$index.mka", listOf(opening) + story)
                }
            listOf(4, 6).forEach { episodes ->
                withClue(episodes) {
                    detector.findMarkers(createSeason(episodes)).forEach { it.shouldBeAt(INTRO to 0.0..25.0) }
                }
            }
        }

        test("an intro that some episodes don't have wins over the shorter logo of all") {
            val logo = createMusic(seed = 6, length = 16.0)
            val files = 6.inParallel { index ->
                val seed = 700 + 10 * index
                val opening = if (index == 5) createSpeech(seed, 40.0) else theme
                encode("logo$index.mka", listOf(logo, createSpeech(seed + 1, 10.0 + index), opening, createSpeech(seed + 2, 130.0)))
            }
            detector.findMarkers(files).take(5).forEachIndexed { index, markers ->
                markers.shouldBeAt(INTRO to 26.0 + index..66.0 + index)
            }
        }

        test("music that some episodes reuse right before or after the intro is not skipped with it") {
            val cue = createMusic(seed = 7, length = 40.0)
            val opening = createMusic(seed = 5, length = 25.0)
            listOf(4 to true, 5 to true, 6 to false).forEach { (episodes, isBefore) ->
                val withCue = if (episodes == 6) 1..3 else 0..<3
                val files = episodes.inParallel { index ->
                    val seed = 800 + 10 * index
                    val scene = if (index in withCue) cue else createSpeech(seed + 2, 40.0)
                    val parts = if (isBefore) listOf(scene, opening) else listOf(opening, scene)
                    val story = listOf(createSpeech(seed, 20.0 + 8 * index)) + parts + createSpeech(seed + 1, 230.0)
                    encode("next$episodes-$isBefore-$index.mka", story)
                }
                withClue("$episodes episodes, before: $isBefore") {
                    detector.findMarkers(files).forEachIndexed { index, markers ->
                        val start = 20.0 + 8 * index + if (isBefore) 40 else 0
                        markers.shouldBeAt(INTRO to start..start + 25)
                    }
                }
            }
        }

        test("a longer version of the intro that only some episodes have is skipped up to where the others end") {
            val short = theme.copyOf(theme.size / 2)
            val files = 6.inParallel { index ->
                val seed = 800 + 10 * index
                val opening = if (index % 2 == 0) short else theme
                encode("version$index.mka", listOf(createSpeech(seed, 5.0 + index), opening, createSpeech(seed + 1, 130.0)))
            }
            detector.findMarkers(files).forEachIndexed { index, markers ->
                withClue(index) { markers.shouldBeAt(INTRO to 5.0 + index..25.0 + index) }
            }
        }

        test("copies of the same episode have no intro") {
            val audio = listOf(theme, createSpeech(400, 220.0), ending)
            detector.findMarkers(3.inParallel { encode("copy$it.mka", audio) }).flatten().shouldBeEmpty()
        }

        test("positions are those of the player, also when the audio starts later or has gaps") {
            val audio = listOf(createSpeech(500, 20.0), theme, createSpeech(501, 200.0), ending)
            val reference = 2.inParallel { index ->
                encode("start$index.mka", listOf(createSpeech(510 + index, 5.0), theme, createSpeech(520 + index, 200.0), ending))
            }
            val late = "-af asetpts=PTS+7.5/TB"
            val film = encodeAudio(ffmpeg, dir.resolve("late.mkv"), audio, "$late $X264 -c:a aac", VIDEO)
            // Like recordings, whose timestamps don't start at zero.
            val recording =
                encodeAudio(ffmpeg, dir.resolve("late.ts"), audio, "$late -output_ts_offset 1000 $X264 -c:a aac", VIDEO)
            val gap = encode("gap.mkv", audio, "-af aselect='not(between(t,2,10))' -c:a aac")
            listOf(film to 7.5, recording to 7.5, gap to 0.0).forEach { (file, offset) ->
                withClue(file) {
                    detector
                        .findMarkers(listOf(file) + reference)
                        .first()
                        .shouldBeAt(INTRO to 20 + offset..60 + offset, CREDITS to 260 + offset..290 + offset)
                }
            }
        }

        test("files that can't be used are reported as such") {
            shouldThrow<MarkerException> { detector.listen(dir.resolve("broken.mkv").apply { writeText("nothing") }) }
            shouldThrow<MarkerException> { detector.findFilmCredits(encode("sound.mka", listOf(theme))) }
            MarkerDetector(dir.resolve("ffmpeg"), MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }).isAvailable() shouldBe false
            detector.isAvailable() shouldBe true
        }

        test("an ffmpeg that is ended from outside or missing is no problem of the file") {
            val file = encode("ended.mka", listOf(theme))

            suspend fun listenWith(exitCode: Int) {
                val broken = dir.resolve("ffmpeg-$exitCode").apply {
                    writeText("#!/bin/sh\nexit $exitCode\n")
                    toFile().setExecutable(true)
                }
                MarkerDetector(broken, MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }).listen(file)
            }
            listOf(126, 127, 130, 137, 143, 255).forEach { withClue(it) { shouldThrow<IOException> { listenWith(it) } } }
            // Crashes and what ffmpeg says about broken files.
            listOf(1, 134, 139, 183, 254).forEach { withClue(it) { shouldThrow<MarkerException> { listenWith(it) } } }
        }

        test("a missing ffprobe is no problem of the file") {
            val file = encode("unprobed.mka", listOf(theme))
            val alone = dir
                .resolve("alone")
                .createDirectories()
                .resolve("ffmpeg")
                .createSymbolicLinkPointingTo(ffmpeg)
            val incomplete = MarkerDetector(alone, MediaFileProbe { FFprobe.atPath(alone.parent) })
            incomplete.isAvailable() shouldBe false
            shouldThrow<IOException> { incomplete.listen(file) }
        }

        test("a file is not blamed for an ffprobe that was ended") {
            val file = encode("probed.mka", listOf(theme))
            var attempts = 0
            val probe = MediaFileProbe { if (++attempts == 1) FFprobe.atPath(dir) else FFprobe.atPath(FFMPEG_DIR) }
            MarkerDetector(ffmpeg, probe).listen(file).start.size shouldBeGreaterThan 0
            attempts shouldBe 2
        }

        test("ffmpeg ends with the caller") {
            val silence = createSilence(120.0)
            val file = encodeAudio(ffmpeg, dir.resolve("long.mka"), List(60) { silence }, "-c:a flac")

            fun processes() = ProcessHandle.current().descendants().toList()
            val job = launch(Dispatchers.IO) { while (true) detector.listen(file) }
            eventually(20.seconds) { processes().size shouldBeGreaterThan 0 }
            job.cancelAndJoin()
            eventually(5.seconds) { processes() shouldHaveSize 0 }
        }

        fun createPicture(
            name: String,
            height: Int,
            draw: Graphics2D.() -> Unit,
        ): Path {
            val picture = BufferedImage(1280, height, BufferedImage.TYPE_INT_RGB)
            picture.createGraphics().run {
                setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                color = Color.WHITE
                draw()
            }
            return dir.resolve(name).also { ImageIO.write(picture, "png", it.toFile()) }
        }

        fun Random.nextName() =
            List(2) { List(nextInt(4, 10)) { 'a' + nextInt(26) }.joinToString("").replaceFirstChar { it.uppercase() } }.joinToString(" ")

        val names by lazy {
            createPicture("credits.png", 6000) {
                val random = Random(3)
                font = Font(Font.SANS_SERIF, Font.PLAIN, 26)
                for (y in 40 until 6000 step 45) {
                    drawString("Assistant of someone", 330, y)
                    drawString(random.nextName(), 700, y)
                }
            }
        }
        val cards by lazy {
            createPicture("cards.png", 14_400) {
                font = Font(Font.SERIF, Font.PLAIN, 40)
                for (y in 360 until 14_400 step 720) drawString("Name $y", 540, y)
            }
        }
        // A wide picture of a stage in the dark.
        val stage by lazy {
            createPicture("stage.png", 720) {
                val random = Random(1)
                for (y in 92 until 628) {
                    for (x in 0 until 1280) {
                        val brightness = x * 18 / 1280 + random.nextInt(4)
                        color = Color(brightness, brightness, brightness)
                        fillRect(x, y, 1, 1)
                    }
                }
                color = Color(220, 210, 180)
                fillRect(600, 300, 60, 130)
            }
        }
        // Lit windows alternate with the dark like letters do.
        val city by lazy {
            createPicture("city.png", 720) {
                val random = Random(2)
                for (x in 0 until 1280 step 150) {
                    for (y in 200 + random.nextInt(200) until 680 step 26) {
                        for (window in 0 until 140 step 15) {
                            if (random.nextInt(3) == 0) fillRect(x + window, y, 8, 13)
                        }
                    }
                }
            }
        }

        /** Five pictures per second, of which every tenth is a keyframe. The inputs are [0:v], [1:v] and so on. */
        fun createFilm(
            name: String,
            filter: String,
            length: Int,
            options: String = "-pix_fmt yuv420p",
            /** Instead of the first one. */
            picture: Path? = null,
        ): Path {
            val file = dir.createDirectories().resolve(name)
            val pictures = listOf(picture ?: names, cards, stage, city).flatMap { listOf("-loop", "1", "-r", "5", "-i", "$it") }
            val command = listOf("$ffmpeg", "-y", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=s=1280x720:r=5") +
                pictures + listOf("-filter_complex", filter, "-t", "$length") +
                "-c:v libx264 -preset ultrafast -g 10".split(" ") + options.split(" ") + "$file"
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
            return file
        }

        /** From their names and filters. */
        suspend fun List<Pair<String, String>>.createFilms(length: Int): List<Path> =
            size.inParallel { createFilm(this[it].first, this[it].second, length) }

        fun credits(
            start: Int,
            end: Int,
            scene: String = "0",
        ) = "[1]crop=1280:720:0:'mod(t*25,5000)'[c];[$scene][c]overlay=enable='between(t,$start,$end)':shortest=0"

        fun stage(
            start: Int,
            end: Int,
        ) = "[0][3]overlay=enable='between(t,$start,$end)':shortest=0"

        fun Duration.shouldBeAround(
            expected: Int,
            tolerance: Double,
        ) = toDouble(SECONDS) shouldBe (expected.toDouble() plusOrMinus tolerance)

        test("credits of films are found by their text on black") {
            val (whole, withScene) = listOf("end.mkv" to credits(500, 700), "scene.mkv" to credits(490, 570)).createFilms(600)
            val untilEnd = detector.findFilmCredits(whole).shouldNotBeNull()
            untilEnd.type shouldBe CREDITS
            untilEnd.start.shouldBeAround(500, tolerance = 3.0)
            // The last keyframe can be earlier, players only need to know that nothing follows.
            (untilEnd.end <= 600.seconds) shouldBe true
            untilEnd.end.shouldBeAround(600, tolerance = 2.0)

            val hardware = mockk<HardwareConversions> {
                coEvery { planFrames(any(), any()) } returns FramePipeline(listOf("-hwaccel", "missing"))
            }
            val fallback = MarkerDetector(ffmpeg, MediaFileProbe { FFprobe.atPath(FFMPEG_DIR) }, hardware)
            fallback.findFilmCredits(whole) shouldBe untilEnd
            coVerify(exactly = 1) { hardware.planFrames(any(), any()) }

            // Nothing of the scene after them may be skipped.
            val scene = detector.findFilmCredits(withScene).shouldNotBeNull()
            scene.start.shouldBeAround(490, tolerance = 3.0)
            (scene.end <= 570.seconds) shouldBe true
            scene.end.shouldBeAround(570, tolerance = 4.0)
        }

        test("a dark scene with something bright is not taken for credits") {
            val moving = "[4]scroll=horizontal=0.001[c];[0][c]overlay=enable='gt(t,810)':shortest=0"
            val films = listOf(
                "stage.mkv" to stage(810, 900),
                "city.mkv" to moving,
                // Right before them, and longer than they are.
                "stage900.mkv" to "${stage(810, 900)}[s];${credits(900, 1000, "s")}",
                "stage930.mkv" to "${stage(805, 915)}[s];${credits(930, 1000, "s")}",
                // After them, where the end can't be told from something that follows.
                "stage-after.mkv" to "${stage(900, 1000)}[s];${credits(810, 900, "s")}",
            ).createFilms(1000)
            films.take(2).forEach { withClue(it) { detector.findFilmCredits(it).shouldBeNull() } }

            listOf(films[2] to 900, films[3] to 930).forEach { (film, start) ->
                withClue(start) {
                    detector.findFilmCredits(film).shouldNotBeNull().run {
                        this.start.shouldBeAround(start, tolerance = 3.0)
                        end.shouldBeAround(1000, tolerance = 2.0)
                    }
                }
            }

            detector.findFilmCredits(films[4]).shouldNotBeNull().run {
                start.shouldBeAround(810, tolerance = 3.0)
                (end <= 900.seconds) shouldBe true
                end.shouldBeAround(900, tolerance = 4.0)
            }
        }

        test("long lists of names have almost no gaps between their lines") {
            // Groups of five, a minute without an empty line, and groups again.
            listOf(false to 28, true to 28, true to 21).forEach { (isUppercase, size) ->
                val lineHeight = size * 6 / 5
                val list = createPicture("list.png", 5120) {
                    val random = Random(4)
                    font = Font(Font.SANS_SERIF, Font.PLAIN, size)
                    for (line in 1..5120 / lineHeight) {
                        val y = line * lineHeight
                        if (line % 6 == 0 && y !in 1500..3600) continue
                        val text = listOf("Assistant of someone", random.nextName()).map { if (isUppercase) it.uppercase() else it }
                        drawString(text[0], 630 - fontMetrics.stringWidth(text[0]), y)
                        drawString(text[1], 650, y)
                    }
                }
                val scroll = "[1]crop=1280:720:0:'min(max(t-820,0)*25,4400)'[c];[0][c]overlay=enable='gt(t,820)':shortest=0"
                withClue("$isUppercase $size") {
                    detector.findFilmCredits(createFilm("list.mkv", scroll, 1000, picture = list)).shouldNotBeNull().run {
                        start.shouldBeAround(820, tolerance = 3.0)
                        end.shouldBeAround(1000, tolerance = 2.0)
                    }
                }
            }
        }

        test("windows below each other and fences are not taken for lines of text") {
            val tower = createPicture("tower.png", 720) {
                val random = Random(3)
                for (x in 400 until 900 step 18) {
                    for (y in 100 until 640 step 30) if (random.nextInt(3) > 0) fillRect(x, y, 10, 14)
                }
            }
            val fence = createPicture("fence.png", 720) { for (x in 200 until 1000 step 16) fillRect(x, 300, 5, 80) }
            listOf(tower, fence).forEach { picture ->
                val film = createFilm("pattern.mkv", "[0][1]overlay=enable='gt(t,500)':shortest=0", 600, picture = picture)
                withClue(picture) { detector.findFilmCredits(film).shouldBeNull() }
            }
        }

        test("subtitles over black are no credits") {
            val subtitle = createPicture("subtitle.png", 720) {
                font = Font(Font.SANS_SERIF, Font.PLAIN, 34)
                drawString("Someone speaks in the dark", 400, 640)
            }
            val scene = "[0][1]overlay=enable='gt(t,500)':shortest=0,drawbox=t=fill:color=black:enable='gt(t,500)*gt(mod(t,5),3)'"
            detector.findFilmCredits(createFilm("subtitles.mkv", scene, 600, picture = subtitle)).shouldBeNull()
        }

        test("credits can show one name after the other") {
            val card = "[2]crop=1280:720:0:'720*mod(floor(t/5),20)',drawbox=t=fill:color=black:enable='gt(mod(t,5),4)'[c]"
            val film = createFilm("cards.mkv", "$card;[0][c]overlay=enable='gt(t,500)':shortest=0", 600)
            detector.findFilmCredits(film).shouldNotBeNull().run {
                start.shouldBeAround(500, tolerance = 5.0)
                end.shouldBeAround(600, tolerance = 2.0)
            }
        }

        test("dark, short and other endings are no credits") {
            val dark = "[0]eq=brightness=-0.35:contrast=0.4"
            listOf(
                "dark.mkv" to dark,
                "black.mkv" to "[0]drawbox=t=fill:color=black:enable='gt(t,200)'",
                "short.mkv" to credits(260, 400),
                "bright.mkv" to "[0]null",
            ).createFilms(300).forEach { withClue(it) { detector.findFilmCredits(it).shouldBeNull() } }
        }
    })
