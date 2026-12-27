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
package anystream.ui.profile

import androidx.compose.ui.input.key.Key
import anystream.models.api.HistoryEntry
import anystream.presentation.history.HistoryScreenModel
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class HistoryScreenTest :
    FunSpec({
        val entry = HistoryEntry(1, "Dune", startedAt = Instant.parse("2026-01-10T12:00:00Z"), watched = 5.minutes)

        test("clearing is in the menu and asks first") {
            val calls = mutableListOf<String>()
            val model = HistoryScreenModel(
                entries = listOf(entry),
                onDeleteAll = { calls += "watched" },
                onClearListens = { calls += "listened" },
                onStatsClicked = { calls += "statistics" },
            )
            ScreenFixture { HistoryScreen(model, {}, {}) }.use { screen ->
                screen.click("Statistics")
                screen.names shouldNotContain "Clear history"
                screen.click("More")
                screen.click("Clear history")
                screen.names shouldContain "Clear history?"
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionCenter)
                calls shouldBe listOf("statistics")

                screen.click("More")
                screen.click("Clear listening history")
                screen.names shouldContain "Clear listening history?"
                screen.click("Clear")
                calls shouldBe listOf("statistics", "listened")
            }
        }

        test("the music that was played can be cleared without any video") {
            ScreenFixture { HistoryScreen(HistoryScreenModel(emptyList(), onClearListens = {}), {}, {}) }.use { screen ->
                screen.click("More")
                screen.names shouldContain "Clear listening history"
                screen.names shouldNotContain "Clear history"
            }
            ScreenFixture { HistoryScreen(HistoryScreenModel(emptyList()), {}, {}) }.use { screen ->
                screen.names shouldNotContain "More"
                screen.names shouldContain "Statistics"
            }
        }
    })
