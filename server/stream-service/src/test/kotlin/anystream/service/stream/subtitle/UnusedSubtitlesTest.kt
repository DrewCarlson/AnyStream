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

import anystream.util.RemovedFiles
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

class UnusedSubtitlesTest :
    FunSpec({
        test("the subtitles of removed videos are deleted from the cache") {
            val cache = tempdir().toPath()
            val extractor = SubtitleExtractor(cache) { error("Nothing to extract") }

            fun findFolder(video: Path): Path {
                val hash = MessageDigest.getInstance("SHA-256").digest("${video.toAbsolutePath()}".toByteArray())
                return cache.resolve(hash.toHexString(0, 16))
            }

            fun Path.addFile(
                name: String,
                age: Duration = 40.days,
            ): Path =
                resolve(name).apply {
                    parent.createDirectories()
                    writeText("12345")
                    setLastModifiedTime(FileTime.fromMillis((Clock.System.now() - age).toEpochMilliseconds()))
                }

            val video = Path("/movies/a.mkv")
            val used = findFolder(video).addFile("10-20/2.srt")
            val unused = findFolder(Path("/movies/b.mkv")).addFile("10-20/2.srt")
            val unfinished = findFolder(Path("/movies/b.mkv")).addFile("partial123/3.ass")
            val recent = findFolder(Path("/movies/c.mkv")).addFile("10-20/2.srt", age = 1.days)
            val unknown = findFolder(Path("/movies/d.mkv")).addFile("10-20/notes.txt")
            val other = cache.addFile("other/10-20/2.srt")

            extractor.removeUnused(listOf(video), Clock.System.now() - 30.days, allowsMany = false) shouldBe RemovedFiles(2, 10)
            listOf(used, recent, unknown, other).all { it.exists() } shouldBe true
            listOf(unused, unfinished, unused.parent.parent).none { it.exists() } shouldBe true
            extractor.close()
        }
    })
