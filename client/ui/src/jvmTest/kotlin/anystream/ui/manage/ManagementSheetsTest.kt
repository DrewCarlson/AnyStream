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
package anystream.ui.manage

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.ImageType
import anystream.models.api.ImageOrigin
import anystream.models.api.MediaField
import anystream.presentation.manage.ArtworkModel
import anystream.presentation.manage.ArtworkOption
import anystream.presentation.manage.ArtworkSection
import anystream.presentation.manage.EditDetailsModel
import anystream.presentation.manage.EditFieldModel
import anystream.presentation.manage.ManagementModel
import anystream.presentation.manage.MatchFinderModel
import anystream.presentation.manage.MatchKind
import anystream.presentation.manage.MatchOption
import anystream.ui.ScreenFixture
import anystream.ui.components.EmptyState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlin.time.Duration.Companion.milliseconds

class ManagementSheetsTest :
    FunSpec({
        val done = mutableListOf<String>()
        beforeTest { done.clear() }

        fun show(
            opened: ManagementModel,
            block: (ScreenFixture) -> Unit,
        ) {
            var model by mutableStateOf(ManagementModel())
            ScreenFixture {
                EmptyState("Album", Icons.Rounded.Album)
                ManagementSheets(model)
            }.use { screen ->
                model = opened
                screen.advance(800.milliseconds)
                block(screen)
            }
        }

        test("details are undone and saved with the remote") {
            val fields = listOf(
                EditFieldModel(MediaField.TITLE, "Title", "Album", isLocked = true, onUndo = { done += "undo" }),
                EditFieldModel(MediaField.YEAR, "Year", "1999"),
                EditFieldModel(MediaField.GENRES, "Genres", "Rock", hint = "Separate several with commas"),
                EditFieldModel(MediaField.OVERVIEW, "Description", "A long text"),
            )
            show(ManagementModel(editing = EditDetailsModel(fields, onSave = { done += "save" }))) { screen ->
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Undo edit of Title"
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionLeft)
                screen.press(Key.DirectionDown, times = 3)
                screen.focused shouldStartWith "Description"
                screen.press(Key.DirectionUp, times = 4)
                screen.focused shouldBe "Save"
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("undo", "save")
            }
        }

        test("a match is chosen with the remote") {
            val options = listOf(
                MatchOption("1", "First", "Artist · 1999", isCurrent = true, onChoose = { done += "first" }),
                MatchOption("2", "Second", "Artist · 2001", onChoose = { done += "second" }),
            )
            show(ManagementModel(matching = MatchFinderModel(MatchKind.ALBUM, "Album", "Artist", options))) { screen ->
                screen.press(Key.DirectionDown, times = 4)
                screen.focused shouldStartWith "Second"
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("second")
            }
        }

        test("a picture is chosen with the remote and given back") {
            fun option(name: String) =
                ArtworkOption(
                    "file:///missing",
                    ImageOrigin.PROVIDER,
                    listOf(name),
                    "Bob",
                    isShown = name == "1",
                    onChoose = { done += name },
                )
            val sections = listOf(
                ArtworkSection(ImageType.POSTER, "Poster", 2f / 3, listOf(option("1"), option("2")), onReset = { done += "reset" }),
                ArtworkSection(ImageType.BACKDROP, "Background", 16f / 9, listOf(option("3"))),
            )
            show(ManagementModel(artwork = ArtworkModel(sections))) { screen ->
                screen.focused shouldStartWith "Poster 1 of 2, Provider, 1"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionUp)
                screen.focused shouldStartWith "Choose Poster automatically"
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("2", "reset")
            }
        }
    })
