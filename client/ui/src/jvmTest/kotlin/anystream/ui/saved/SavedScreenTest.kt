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
package anystream.ui.saved

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import anystream.presentation.downloads.SavedItem
import anystream.presentation.downloads.SavedScreenModel
import anystream.presentation.downloads.SavedTitle
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

private const val QUESTION = "Remove Harbor Lights from this device?"

/** Also what isn't the first text of a row. */
private val ScreenFixture.texts: List<String>
    get() = nodes.flatMap { node ->
        node.config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text }
    }

class SavedScreenTest :
    FunSpec({
        /** Without what was removed. */
        class Fixture {
            val calls = mutableListOf<String>()
            private val movie = SavedItem("movie", "Dune", detail = null, status = "4.0 GB", onPlay = { calls += "play Dune" })
            private val show = SavedTitle(
                id = "show",
                name = "Harbor Lights",
                detail = "2 episodes · 3.0 GB",
                items = (1..2).map { number ->
                    SavedItem(
                        id = "episode $number",
                        name = "Harbor Lights",
                        detail = "S1 E$number",
                        status = "1.5 GB",
                        onPlay = { calls += "play E$number" },
                        onRemove = { calls += "remove E$number" },
                    )
                },
                isKept = true,
                onRemove = { remove("show") },
            )
            var model by mutableStateOf(
                SavedScreenModel(
                    saving = listOf(
                        SavedItem("saving", "Heat", null, "0.9 of 1.4 GB", progress = .64f, onRemove = { calls += "cancel Heat" }),
                        SavedItem("failed", "Alien", null, "Saving stopped.", hasFailed = true, onRetry = { calls += "retry Alien" }),
                    ),
                    titles = listOf(SavedTitle("movie", "Dune", "4.0 GB", listOf(movie), onRemove = { remove("movie") }), show),
                    usedSpace = 7_900_000_000,
                    freeSpace = 41_000_000_000,
                    onSettingsClicked = { calls += "settings" },
                ),
            )

            private fun remove(id: String) {
                calls += "remove $id"
                model = model.copy(titles = model.titles?.filter { it.id != id })
            }
        }

        fun phone(content: Fixture) =
            ScreenFixture(
                width = 390,
                height = 800,
                density = Density(1f, 1f),
                isTelevision = false,
                hasTabs = false,
                screens = mapOf("saved" to { SavedScreen(content.model, {}) }),
            )

        test("what is saved can be played, and what isn't complete can be tried again") {
            val content = Fixture()
            phone(content).use { screen ->
                screen.texts shouldContainAll
                    listOf("Saved", "7.9 GB used, 41.0 GB free", "Being saved", "On this device", "Heat", "0.9 of 1.4 GB")
                screen.click("Cancel saving Heat")
                screen.click("Alien")
                screen.click("Dune")
                screen.click("Settings")
                content.calls shouldBe listOf("cancel Heat", "retry Alien", "play Dune", "settings")
                screen.boundsOf("Cancel saving Heat").run { minOf(width, height) } shouldBeGreaterThanOrEqual 40f
            }
        }

        test("the episodes of a show unfold and are played and removed on their own") {
            val content = Fixture()
            phone(content).use { screen ->
                screen.names shouldNotContain "S1 E1"
                screen.click("Harbor Lights")
                screen.click("S1 E2")
                screen.click("Remove Harbor Lights · S1 E1")
                screen.names shouldContain "Remove Harbor Lights · S1 E1 from this device?"
                screen.click("Remove")
                content.calls shouldBe listOf("play E2", "remove E1")
                screen.click("Harbor Lights")
                screen.names shouldNotContain "S1 E1"
            }
        }

        test("removing asks, and a remote control keeps its place") {
            val content = Fixture()
            content.model = content.model.copy(saving = emptyList())
            ScreenFixture { SavedScreen(content.model, {}) }.use { screen ->
                screen.focused shouldBe "Dune"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Harbor Lights"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Remove Harbor Lights"
                screen.press(Key.DirectionCenter)
                screen.names shouldContain QUESTION
                screen.names shouldContain "It stays in the library. Its next episodes are no longer saved."
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionCenter)
                screen.names shouldNotContain QUESTION
                screen.focused shouldBe "Remove Harbor Lights"
                content.calls shouldBe emptyList()

                screen.press(Key.DirectionCenter)
                screen.moveTo("Remove", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                content.calls shouldBe listOf("remove show")
                screen.names shouldNotContain "Harbor Lights"
                (screen.focused == null) shouldBe false
            }
        }

        test("nothing saved says what to do") {
            ScreenFixture(isTelevision = false) { SavedScreen(SavedScreenModel(emptyList(), emptyList()), {}) }.use { screen ->
                screen.names.single { it.startsWith("Nothing") } shouldStartWith "Nothing saved."
                screen.names shouldNotContain "On this device"
            }
        }
    })
