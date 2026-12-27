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
package anystream.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

private val first = listOf("One", "Two", "Three").map { HomeRow(it, it, isHidden = it == "Three") }

@Composable
private fun HomeRows(home: HomeSettingsScreenModel) {
    val settings = settings(listOf(page("home", "Home screen", screenGroup("home.rows", "Rows"))))
    SettingsPageScreen(SettingsPageScreenModel("home"), settings, {}, onBackClick = null, slots = SettingsSlots(home = home))
}

class HomeRowItemsTest :
    FunSpec({
        fun screen(
            rows: Changing<List<HomeRow>>,
            isTelevision: Boolean = false,
        ): ScreenFixture {
            val content = @Composable { HomeRows(HomeSettingsScreenModel.Loaded(rows.value, onRowsChange = { rows.value = it })) }
            return if (isTelevision) television(content) else phone(content = content)
        }

        test("the menu of the handle moves a row") {
            val rows = Changing(first)
            screen(rows).use { screen ->
                screen.click("Move One")
                screen.names.contains("Move up") shouldBe false
                screen.click("Move down")
            }
            rows.value.map { it.id } shouldBe listOf("Two", "One", "Three")
        }

        test("a row follows the finger and is saved when it is released") {
            val rows = Changing(first)
            screen(rows).use { screen ->
                val start = screen.boundsOf("Move One").center
                screen.swipe(start, start + Offset(0f, 90f), 400.milliseconds)
            }
            rows.value.map { it.id } shouldBe listOf("Two", "One", "Three")
        }

        test("a row is hidden with its switch") {
            val rows = Changing(first)
            screen(rows).use { it.click("One") }
            rows.value.map { it.isHidden } shouldBe listOf(true, false, true)
        }

        test("a remote control moves a row with buttons") {
            val rows = Changing(first)
            screen(rows, isTelevision = true).use { screen ->
                screen.focused shouldBe "One"
                screen.press(Key.DirectionRight, times = 2)
                screen.focused shouldBe "Move One down"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Move One down"
            }
            rows.value.map { it.id } shouldBe listOf("Two", "One", "Three")
        }

        test("the rows of home are hidden, moved and reset with the remote") {
            val usualRows = listOf("A", "B", "C").map { HomeRow(it, "Row $it") }
            var rows by mutableStateOf(usualRows)
            television {
                HomeRows(
                    HomeSettingsScreenModel.Loaded(
                        rows = rows,
                        onRowsChange = { rows = it },
                        onReset = { rows = usualRows }.takeIf { rows != usualRows },
                    ),
                )
            }.use { screen ->
                screen.focused shouldBe "Row A"
                screen.press(Key.DirectionCenter)
                rows.map { it.isHidden } shouldBe listOf(true, false, false)

                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Row B"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Move Row B up"
                // The second time it is the first one already.
                repeat(2) {
                    screen.press(Key.DirectionCenter)
                    rows.map { it.id } shouldBe listOf("B", "A", "C")
                    screen.focused shouldBe "Move Row B up"
                }

                screen.moveTo("Restore defaults", Key.DirectionDown)
                // It keeps the focus when there is nothing left to reset.
                repeat(2) {
                    screen.press(Key.DirectionCenter)
                    rows shouldBe usualRows
                    screen.focused shouldBe "Restore defaults"
                }
            }
        }

        test("only rows that were added can be removed") {
            var rows by mutableStateOf(listOf(HomeRow("popular", "Popular"), HomeRow("playlist:1", "Rainy days")))
            phone {
                HomeRows(HomeSettingsScreenModel.Loaded(rows, onRowsChange = { rows = it }))
            }.use { screen ->
                screen.names shouldNotContain "Remove Popular"
                screen.click("Remove Rainy days")
                rows.map { it.title } shouldBe listOf("Popular")
            }
        }

        test("a row that moves out of sight is followed") {
            var rows by mutableStateOf((1..12).map { HomeRow("$it", "Row $it") })
            television {
                HomeRows(HomeSettingsScreenModel.Loaded(rows, onRowsChange = { rows = it }))
            }.use { screen ->
                screen.press(Key.DirectionRight, times = 2)
                screen.focused shouldBe "Move Row 1 down"
                screen.press(Key.DirectionCenter, times = 11)
                rows.last().id shouldBe "1"
                screen.focused shouldBe "Move Row 1 down"
                screen.boundsOf("Move Row 1 down").run { (height > 0 && bottom <= 540).shouldBeTrue() }
            }
        }

        test("every kind of new titles is hidden on its own") {
            var rows by mutableStateOf(HomeRowType.entries.map { HomeRow(it.id, it.title) })
            phone {
                HomeRows(HomeSettingsScreenModel.Loaded(rows, onRowsChange = { rows = it }))
            }.use { screen ->
                fun isHidden(type: HomeRowType) = rows.single { it.id == type.id }.isHidden
                screen.click(HomeRowType.RECENTLY_ADDED_MUSIC.title)
                isHidden(HomeRowType.RECENTLY_ADDED_MUSIC) shouldBe true
                isHidden(HomeRowType.RECENTLY_ADDED_MOVIES) shouldBe false
                // What was only hidden by default is stored with the first change.
                isHidden(HomeRowType.UNFINISHED_SHOWS) shouldBe true
            }
        }
    })
