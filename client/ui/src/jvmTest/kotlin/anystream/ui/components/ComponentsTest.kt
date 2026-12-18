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
package anystream.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.MetadataId
import anystream.ui.ScreenFixture
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.ToggleRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

private fun phone(content: @Composable () -> Unit) =
    ScreenFixture(390, 844, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

class ComponentsTest :
    FunSpec({
        test("the overflow menu starts at its first action and closes when one is chosen") {
            val chosen = mutableListOf<String>()
            val groups = listOf(
                MenuGroup(emptyList()),
                MenuGroup(MenuAction("Edit") { chosen += "Edit" }, null),
                MenuGroup(MenuAction("Delete", isDestructive = true) { chosen += "Delete" }),
            )
            ScreenFixture { OverflowMenu(groups, isFirst = true) }.use { screen ->
                screen.focused shouldBe "More"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Edit"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Delete"
                screen.press(Key.DirectionCenter)
                chosen shouldBe listOf("Delete")
                screen.names shouldNotContain "Edit"
                screen.focused shouldBe "More"
            }
            phone { OverflowMenu(groups, title = "Movie") }.use { screen ->
                screen.click("More")
                // Only a sheet needs to tell what it belongs to.
                screen.names shouldContain "Movie"
                screen.click("Edit")
                chosen shouldBe listOf("Delete", "Edit")
            }
        }

        test("an overflow menu without actions has no button") {
            phone { OverflowMenu(listOf(MenuGroup(emptyList()))) }.use { it.names shouldNotContain "More" }
        }

        test("a disabled icon button does nothing, but keeps the focus") {
            var clicks = 0
            ScreenFixture { RoundIconButton(Icons.Rounded.Shuffle, "Shuffle", { clicks++ }, isEnabled = false, isFirst = true) }.use {
                it.focused shouldBe "Shuffle"
                it.press(Key.DirectionCenter)
                clicks shouldBe 0
                (SemanticsProperties.Disabled in it.node("Shuffle").config).shouldBeTrue()
            }
        }

        test("the title of a row is a link, except on TVs") {
            var opened = 0
            phone { SectionHeader("Movies", linkLabel = "All movies", onClick = { opened++ }) }.use { screen ->
                screen.nodes
                    .first { it.config.getOrNull(SemanticsActions.OnClick)?.label == "All movies" }
                    .config[SemanticsActions.OnClick]
                    .action!!()
                opened shouldBe 1
            }
            ScreenFixture { SectionHeader("Movies", onClick = {}) }.use { screen ->
                screen.names shouldContain "Movies"
                screen.nodes.any { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show all" }.shouldBeFalse()
            }
        }

        test("the rows of a group of settings can be used with a remote control") {
            var isChecked = false
            var opened = 0
            ScreenFixture {
                SettingsGroup("On this device", description = "Not on your others") {
                    ToggleRow("Autoplay", null, isChecked, isEnabled = true, onCheckedChange = { isChecked = it }, isFirst = true)
                    NavigationRow("Downloads", onClick = { opened++ }, value = "3")
                }
            }.use { screen ->
                screen.focused shouldBe "Autoplay"
                screen.press(Key.DirectionCenter)
                isChecked.shouldBeTrue()
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Downloads"
                screen.press(Key.DirectionCenter)
                opened shouldBe 1
            }
        }

        test("what went wrong can be tried again with a remote control") {
            var retries = 0
            ScreenFixture { ErrorState("Couldn't load your shows.", onRetry = { retries++ }) }.use {
                it.focused shouldBe "Try again"
                it.press(Key.DirectionCenter)
                retries shouldBe 1
            }
        }

        test("the button of an error can be scrolled to in a low window") {
            val error = @Composable { ErrorState("Couldn't load your shows.", onRetry = {}, onDownloadsClick = {}) }
            ScreenFixture(640, 160, isTelevision = false, hasTabs = false, screens = mapOf("screen" to error)).use { screen ->
                repeat(5) { screen.scrollAt(320f, 80f) }
                // Only what is visible has a size.
                (screen.boundsOf("Watch downloads").height > 30f).shouldBeTrue()
            }
            // A list that scrolls itself.
            phone { LazyColumn { item { ErrorState("Couldn't load your shows.", onRetry = {}) } } }.use {
                it.names shouldContain "Couldn't load your shows."
            }
        }

        test("covers and skeletons are drawn, and only the loading is read to the user") {
            phone {
                Column {
                    PosterCover(emptyList())
                    PosterCover((1..5).map { MetadataId("$it") })
                    Skeleton {
                        Column {
                            SkeletonRow()
                            SkeletonText()
                            SkeletonGrid()
                        }
                    }
                }
            }.use { it.names shouldBe listOf("Loading") }
        }
    })
