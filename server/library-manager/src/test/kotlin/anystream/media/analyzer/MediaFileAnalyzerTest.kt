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
package anystream.media.analyzer

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.StreamEncodingType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import java.io.File
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

internal val FFMPEG_DIR: Path? = System
    .getenv("PATH")
    .orEmpty()
    .split(File.pathSeparator)
    .plus("/opt/homebrew/bin")
    .map(::Path)
    .firstOrNull { it.resolve("ffmpeg").exists() && it.resolve("ffprobe").exists() }

class MediaFileAnalyzerTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val dir = tempdir().toPath()

        // Streams of Matroska files have no duration.
        listOf("mkv", "mp4").forEach { type ->
            test("the length of a video in $type is known").config(enabled = FFMPEG_DIR != null) {
                val file = dir.resolve("video.$type")
                val command = "$FFMPEG_DIR/ffmpeg -y -loglevel error -f lavfi -i testsrc2=s=64x64:d=3 -c:v mpeg4 $file"
                check(ProcessBuilder(command.split(' ')).inheritIO().start().waitFor() == 0)
                libraryDao.insertDefaultLibraries()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val directory = libraryDao.insertDirectory(null, library.id, "$dir")
                val link = file.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                mediaLinkDao.insertLink(link)

                MediaFileAnalyzer({ FFprobe.atPath(FFMPEG_DIR) }, mediaLinkDao).analyzeMediaFiles(listOf(link.id))
                val video = mediaLinkDao.findStreamEncodings(link.id).first { it.type == StreamEncodingType.VIDEO }
                video.duration.shouldNotBeNull() shouldBeGreaterThan 2.seconds
            }
        }

        test("a file outside of the libraries is measured without storing anything").config(enabled = FFMPEG_DIR != null) {
            val analyzer = MediaFileAnalyzer({ FFprobe.atPath(FFMPEG_DIR) }, mediaLinkDao)
            val file = dir.resolve("download.mkv")
            val command = "$FFMPEG_DIR/ffmpeg -y -loglevel error -f lavfi -i testsrc2=s=64x64:d=3 -c:v mpeg4 $file"
            check(ProcessBuilder(command.split(' ')).inheritIO().start().waitFor() == 0)
            val measured = analyzer.measure(file).shouldNotBeNull()
            measured.duration.shouldNotBeNull() shouldBeGreaterThan 2.seconds
            measured.streams.single().run { listOf(type, width, height) } shouldBe listOf(StreamEncodingType.VIDEO, 64, 64)
            mediaLinkDao.all() shouldBe emptyList()

            val subtitles = dir.resolve("download.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n") }
            analyzer
                .measure(subtitles)
                .shouldNotBeNull()
                .streams
                .single()
                .type shouldBe StreamEncodingType.SUBTITLE
        }

        test("the sound of music is read without its cover and without storing anything").config(enabled = FFMPEG_DIR != null) {
            val analyzer = MediaFileAnalyzer({ FFprobe.atPath(FFMPEG_DIR) }, mediaLinkDao)
            libraryDao.insertDefaultLibraries()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MUSIC }
            val directory = libraryDao.insertDirectory(null, library.id, "$dir")
            val cover = dir.resolve("front.png")
            val track = dir.resolve("track.mp3")
            listOf(
                "-f lavfi -i testsrc2=s=32x32:d=1 -frames:v 1 $cover",
                "-f lavfi -i sine=d=3 -i $cover -map 0 -map 1 -c:v copy -disposition:v attached_pic $track",
            ).forEach {
                check(ProcessBuilder("$FFMPEG_DIR/ffmpeg -y -loglevel error $it".split(' ')).inheritIO().start().waitFor() == 0)
            }
            val broken = dir.resolve("broken.mp3").apply { writeText("broken") }
            val links = listOf(track, broken).map { it.toMediaLink(MediaKind.MUSIC, Descriptor.AUDIO, directory.id) } +
                broken.toMediaLink(MediaKind.MUSIC, Descriptor.AUDIO, directory.id).copy(filePath = "$dir/missing.mp3")
            val (id, streams) = analyzer.readAudioFiles(links).entries.single()
            id shouldBe links.first().id
            streams.single().run { listOf(type, codecName, mediaLinkId) } shouldBe listOf(StreamEncodingType.AUDIO, "mp3", id)
            streams.single().duration.shouldNotBeNull() shouldBeGreaterThan 2.seconds
        }

        test("covers, fonts and unknown streams are left out, with the video first").config(enabled = FFMPEG_DIR != null) {
            val cover = dir.resolve("cover.png")
            val subtitles = dir.resolve("mixed.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n") }
            val font = dir.resolve("font.ttf").apply { writeText("font") }
            val file = dir.resolve("mixed.mkv")
            listOf(
                "-f lavfi -i testsrc2=s=32x32:d=1 -frames:v 1 $cover",
                "-f lavfi -i sine=d=3 -f lavfi -i testsrc2=s=64x64:d=3 -i $subtitles -map 2 -map 0 -map 1 -map 0 " +
                    "-c:v mpeg4 -c:a aac -metadata:s:a:0 language=fre -metadata:s:a:1 title=Second " +
                    "-attach $cover -metadata:s:4 mimetype=image/png -attach $font -metadata:s:5 mimetype=font/ttf $file",
            ).forEach {
                check(ProcessBuilder("$FFMPEG_DIR/ffmpeg -y -loglevel error $it".split(' ')).inheritIO().start().waitFor() == 0)
            }
            val calls = AtomicInteger()
            val analyzer = MediaFileAnalyzer(
                {
                    calls.incrementAndGet()
                    FFprobe.atPath(FFMPEG_DIR)
                },
                mediaLinkDao,
            )
            val streams = analyzer.measure(file).shouldNotBeNull().streams
            streams.map { it.type to it.index } shouldBe listOf(
                StreamEncodingType.VIDEO to 2,
                StreamEncodingType.AUDIO to 1,
                StreamEncodingType.AUDIO to 3,
                StreamEncodingType.SUBTITLE to 0,
            )
            streams.map { it.language to it.title }.subList(1, 3) shouldBe listOf("fre" to null, null to "Second")
            calls.get() shouldBe 1

            val program = dir.resolve("unknown").createDirectories().resolve("ffprobe")
            val audio = """{"index":2,"codec_type":"audio","disposition":{"default":1}}"""
            val json = """{"streams":[{"index":0},{"index":1,"codec_type":"unknown"},$audio]}"""
            program.writeText("#!/bin/sh\necho '$json'\n")
            program.setPosixFilePermissions(PosixFilePermissions.fromString("rwx------"))
            MediaFileAnalyzer({ FFprobe.atPath(program.parent) }, mediaLinkDao)
                .measure(file)
                .shouldNotBeNull()
                .streams
                .single()
                .type shouldBe StreamEncodingType.AUDIO
        }

        test("a cancelled analysis ends its ffprobe") {
            val program = dir.resolve("hanging").createDirectories().resolve("ffprobe")
            val pid = dir.resolve("pid")
            program.writeText("#!/bin/sh\necho $$ > $pid.new\nmv $pid.new $pid\nexec sleep 60\n")
            program.setPosixFilePermissions(PosixFilePermissions.fromString("rwx------"))
            val file = dir.resolve("hanging.mkv").apply { writeText("video") }
            val measuring = async { MediaFileAnalyzer({ FFprobe.atPath(program.parent) }, mediaLinkDao).measure(file) }
            eventually(10.seconds) { pid.exists() shouldBe true }
            val process = ProcessHandle.of(pid.readText().trim().toLong()).get()
            measuring.cancelAndJoin()
            eventually(10.seconds) { process.isAlive shouldBe false }
        }

        test("a broken file is told from one that can't be checked").config(enabled = FFMPEG_DIR != null) {
            val analyzer = MediaFileAnalyzer({ FFprobe.atPath(FFMPEG_DIR) }, mediaLinkDao)
            val broken = dir.resolve("broken.mkv").apply { writeText("no video") }
            analyzer.measure(broken).shouldNotBeNull().streams shouldBe emptyList()
            val zeros = dir.resolve("zeros.mkv").apply { writeBytes(ByteArray(3_000_000)) }
            analyzer.measure(zeros).shouldNotBeNull().streams shouldBe emptyList()

            // Without ffprobe, or with one that fails for another reason.
            MediaFileAnalyzer({ FFprobe.atPath(dir.resolve("nowhere")) }, mediaLinkDao).measure(broken) shouldBe null
            val program = dir.resolve("failing").createDirectories().resolve("ffprobe")
            program.writeText("#!/bin/sh\necho 'Cannot allocate memory' >&2\nexit 1\n")
            program.setPosixFilePermissions(PosixFilePermissions.fromString("rwx------"))
            MediaFileAnalyzer({ FFprobe.atPath(program.parent) }, mediaLinkDao).measure(broken) shouldBe null
            broken.setPosixFilePermissions(PosixFilePermissions.fromString("---------"))
            analyzer.measure(broken) shouldBe null
        }

        test("missing files and folders can't be measured") {
            val analyzer = MediaFileAnalyzer({ error("ffprobe should not be called") }, mediaLinkDao)
            analyzer.measure(dir.resolve("missing.mkv")) shouldBe null
            analyzer.measure(dir) shouldBe null
        }
    })
