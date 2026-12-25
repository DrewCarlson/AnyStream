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
package anystream.jobs

import anystream.db.bindFileSystem
import anystream.models.MediaLinkId
import anystream.util.RemovedFiles
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class PreviewStoreTest :
    FunSpec({
        val fs by bindFileSystem()

        test("the pictures of removed videos are deleted, but no other files") {
            val store = PreviewStore(fs.getPath("/data"))

            fun Path.addFile() =
                apply {
                    parent.createDirectories()
                    writeText("12345")
                    setLastModifiedTime(FileTime.fromMillis((Clock.System.now() - 2.days).toEpochMilliseconds()))
                }

            fun addPictures(id: String): Path =
                store.prepare(MediaLinkId(id)).apply {
                    addFile()
                    resolveSibling("version").addFile()
                }

            val used = addPictures("video-01")
            val unused = addPictures("video-02")
            unused.resolveSibling("index-sd.bif.frames").resolve("000001.jpg").addFile()
            val recent = addPictures("video-03").apply { writeText("recent") }
            val other = addPictures("video-04")
            val unknown = other.resolveSibling("notes.txt").addFile()
            val misplaced = fs.getPath("/data/previews/zz/video-02/index-sd.bif").addFile()

            store.removeUnused(Clock.System.now() - 1.days, allowsMany = false) { ids ->
                ids.filter { it.value == "video-01" }.toSet()
            } shouldBe RemovedFiles(5, 25)
            listOf(used, recent, unknown, misplaced).all { it.exists() } shouldBe true
            listOf(unused.parent, other).none { it.exists() } shouldBe true
        }
    })
