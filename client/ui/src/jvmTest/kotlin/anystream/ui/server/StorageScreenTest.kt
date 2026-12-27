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
package anystream.ui.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.StorageFile
import anystream.presentation.server.ServerFilesKind
import anystream.presentation.server.ServerFilesRow
import anystream.presentation.server.StorageDiskRow
import anystream.presentation.server.StorageFilter
import anystream.presentation.server.StorageItem
import anystream.presentation.server.StorageLibraryRow
import anystream.presentation.server.StorageListModel
import anystream.presentation.server.StorageModel
import anystream.presentation.server.StorageRemoval
import anystream.presentation.server.StorageSummary
import anystream.presentation.server.StorageVersionRow
import anystream.presentation.server.StorageView
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

private val summary = StorageSummary(
    disks = listOf(StorageDiskRow("Movies", listOf("1.0 TB free of 4.0 TB"), usedShare = .75f)),
    libraries = listOf(StorageLibraryRow(LibraryId("movies"), "Films", "2.0 TB · 1 file", share = 1f)),
    serverFiles = listOf(ServerFilesRow(ServerFilesKind.DOWNLOADS, listOf("5.0 GB · 2 files"), canDelete = true)),
)

private val titles = listOf("a", "b").map { StorageItem.Title(MetadataId(it), "Title $it", "1 video", "5.0 GB") }

class StorageScreenTest :
    FunSpec({
        test("a title is selected and removed with the remote control") {
            var selected by mutableStateOf(emptySet<MetadataId>())
            val opened = mutableListOf<MetadataId>()
            val removed = mutableListOf<MetadataId>()
            ScreenFixture {
                val list = StorageListModel(
                    items = titles,
                    selectedTitles = selected,
                    onToggleTitle = { selected = if (it in selected) selected - it else selected + it },
                    onRemoveTitle = { removed += it },
                )
                OverviewPageScreen(StorageModel(summary, list = list), { opened += it }, {})
            }.use { screen ->
                screen.focused shouldBe "Movies"
                screen.moveTo("Title a", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                selected shouldBe setOf(MetadataId("a"))
                screen.focused shouldBe "Title a"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "More options for Title a"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Open details"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Remove from library"
                screen.press(Key.DirectionCenter)
                removed shouldBe listOf(MetadataId("a"))
                opened.shouldBeEmpty()
            }
        }

        test("files are only deleted from the disk after the switch was turned on") {
            val answers = mutableListOf<Boolean>()
            val files = listOf(StorageFile(MediaLinkId("1"), "/movies/a.mkv", 5))

            fun model(canDeleteFiles: Boolean) =
                StorageModel(
                    summary = summary,
                    list = StorageListModel(items = titles),
                    removal = StorageRemoval(files, "5 KB", canDeleteFiles, onRemove = { answers += it }),
                )
            ScreenFixture { OverviewPageScreen(model(canDeleteFiles = true), {}, {}) }.use { screen ->
                screen.names shouldContain "Remove 1 video?"
                screen.names shouldContain "/movies/a.mkv"
                // Pressing it without looking removes nothing.
                screen.focused shouldBe "Also delete the files from disk"
                screen.click("Remove")
                screen.click("Also delete the files from disk")
                screen.names shouldNotContain "Remove"
                screen.click("Delete files")
                answers shouldBe listOf(false, true)
            }
            ScreenFixture { OverviewPageScreen(model(canDeleteFiles = false), {}, {}) }.use {
                it.names shouldNotContain "Also delete the files from disk"
                it.focused shouldNotBe "Remove"
            }
        }

        test("what the server made is deleted after a question") {
            val deleted = mutableListOf<ServerFilesKind>()
            val model = StorageModel(summary, onDeleteServerFiles = { deleted += it })
            ScreenFixture { OverviewPageScreen(model, {}, {}) }.use { screen ->
                screen.moveTo("Transcoded files for devices", Key.DirectionDown)
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "More for Transcoded files for devices"
                screen.press(Key.DirectionCenter)
                screen.click("Delete all")
                screen.names shouldContain "Delete all transcoded files for devices?"
                deleted.shouldBeEmpty()
                screen.click("Delete")
                deleted shouldBe listOf(ServerFilesKind.DOWNLOADS)
            }
        }

        test("controls have names and large enough touch areas on phones and tablets") {
            val versions = StorageItem.Versions(
                id = MetadataId("a"),
                title = "Title",
                files = listOf("1", "2").map { StorageVersionRow(StorageFile(MediaLinkId(it), "/$it.mkv", 5), "4K", isDuplicate = true) },
            )
            val list = StorageListModel(
                filter = StorageFilter(StorageView.VERSIONS),
                items = listOf(versions),
                selectedFiles = setOf(MediaLinkId("1")),
            )
            listOf(390 to 1600, 1194 to 1600).forEach { (width, height) ->
                ScreenFixture(
                    width = width,
                    height = height,
                    isTelevision = false,
                    hasTabs = false,
                    screens = mapOf("storage" to { OverviewPageScreen(StorageModel(summary, list = list), {}, {}) }),
                ).use { screen ->
                    screen.names shouldContain "1 selected"
                    screen.names shouldContain "Select all shown"
                    screen.names shouldContain "More options for /1.mkv"
                    val controls = screen.nodes.filter { SemanticsActions.OnClick in it.config }
                    controls
                        .filter { it.touchBoundsInRoot.run { this.width < 48 || this.height < 48 } }
                        .map { it.boundsInRoot }
                        .shouldBeEmpty()
                }
            }
        }
    })
