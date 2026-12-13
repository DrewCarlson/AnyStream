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
import java.io.File
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists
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
    })
