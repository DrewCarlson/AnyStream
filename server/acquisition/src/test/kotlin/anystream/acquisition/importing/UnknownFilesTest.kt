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
package anystream.acquisition.importing

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.isReadable
import kotlin.io.path.writeText

private const val FOLDER = "/movies/Quiet River (2024)"

class UnknownFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun ImportFixture.hasAny(): Boolean {
            val libraryId = checkNotNull(movies.libraryId)
            val title = titles.load(MetadataId("movie")).shouldNotBeNull()
            val videos = releases.findVideos(libraryId, listOf(title.id))
            return UnknownFiles(libraries, imports, links, this.fs).hasAny(libraryId, version = null, title, videos)
        }

        test("only a video in the folder of the movie counts") {
            with(ImportFixture(db, fs).prepare()) {
                hasAny() shouldBe false
                val folder = at(FOLDER).createDirectories()
                hasAny() shouldBe false
                folder.resolve("Quiet River.nfo").writeText("text")
                hasAny() shouldBe false
                folder.resolve("Quiet River.mkv").writeText("a video")
                hasAny() shouldBe true
            }
        }

        test("a folder that can't be read could have a video") {
            val root = Files.createTempDirectory("unknown-files").toRealPath()
            try {
                with(ImportFixture(db, FileSystems.getDefault(), root.toString()).prepare()) {
                    val folder = at(FOLDER).createDirectories()
                    hasAny() shouldBe false
                    Files.setPosixFilePermissions(folder, emptySet())
                    try {
                        // Some users can read everything.
                        if (!folder.isReadable()) hasAny() shouldBe true
                    } finally {
                        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
                    }
                }
            } finally {
                root.toFile().deleteRecursively()
            }
        }
    })
