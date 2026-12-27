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
package anystream.service.stream

import anystream.db.SettingsDao
import anystream.models.MediaLinkId
import anystream.settings.ServerSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import java.nio.file.FileSystems
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile

class PreRollVideosTest :
    FunSpec({
        fun videosIn(folder: String) =
            PreRollVideos(
                mockk<SettingsDao> {
                    coEvery { get(ServerSettings.PreRollFolder) } returns
                        checkNotNull(ServerSettings.PreRollFolder.read(folder))
                },
                FileSystems.getDefault(),
            )

        test("a video of the folder is found again by its id, and leaves no traces like an extra") {
            val folder = tempdir().toPath()
            val file = folder.resolve("Welcome.MP4").createFile()
            folder.resolve("notes.txt").createFile()
            folder.resolve("more.mkv").createDirectory()
            val videos = videosIn("\"$folder\"")
            val id = videos.findRandom().shouldNotBeNull()
            val mediaLink = videos.find(id).shouldNotBeNull()
            mediaLink.id shouldBe id
            mediaLink.filePath shouldBe "$file"
            mediaLink.metadataId shouldBe null
            (mediaLink.extraType != null) shouldBe true
            videos.find(MediaLinkId("preroll-other")) shouldBe null
            videos.find(MediaLinkId("other")) shouldBe null
            // It was turned off in the meantime.
            videosIn("").find(id) shouldBe null
        }

        test("there is none without a folder") {
            val folder = tempdir().toPath()
            listOf("", "$folder", "$folder/missing", "\u0000").forEach { videosIn(it).findRandom() shouldBe null }
        }
    })
