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

import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.service.stream.FFMPEG_DIR
import anystream.service.stream.FFmpegInstalled
import anystream.service.stream.markers.createMusic
import anystream.service.stream.markers.encodeAudio
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

@EnabledIf(FFmpegInstalled::class)
class LyricsReaderTest :
    FunSpec({
        val ffmpeg = FFMPEG_DIR!!.resolve("ffmpeg")
        val reader = LyricsReader(ffmpeg)

        suspend fun texts(track: Path) = reader.read(track).lines.map { it.text }

        test("lines with a time are preferred, then files") {
            val dir = tempdir().toPath()
            val music = listOf(createMusic(seed = 1, length = 1.0))
            val track = encodeAudio(ffmpeg, dir.resolve("Song.flac"), music, "-metadata LYRICS=[00:01.00]Tag")
            dir.resolve("Other.lrc").writeText("[00:01.00]Other")
            val text = dir.resolve("song.TXT").apply { writeText("Text") }
            reader.read(track) shouldBe Lyrics(listOf(LyricsLine("Tag", 1.seconds)))

            val synchronized = dir.resolve("song.lrc").apply { writeText("[00:02.00]File") }
            reader.read(track) shouldBe Lyrics(listOf(LyricsLine("File", 2.seconds)))

            synchronized.deleteExisting()
            val plain = encodeAudio(ffmpeg, dir.resolve("Song.mp3"), music, "-metadata lyrics=Tag")
            texts(plain) shouldBe listOf("Text")
            text.deleteExisting()
            texts(plain) shouldBe listOf("Tag")
        }

        test("a track without lyrics has no lines") {
            val dir = tempdir().toPath()
            reader.read(dir.resolve("missing.mp3")) shouldBe Lyrics()
            reader.read(dir.resolve("missing/missing.mp3")) shouldBe Lyrics()
        }
    })
