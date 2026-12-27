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
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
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
