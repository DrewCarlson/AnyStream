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
package anystream.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import anystream.routing.Routes
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.keepsFocus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

private fun screen(
    vararg keys: String,
    tab: Routes = Routes.Home,
    isBesideList: Boolean = false,
) = OpenScreen(keys.last(), keys.toList(), tab, isBesideList = isBesideList)

@Composable
private fun Buttons(
    vararg names: String,
    onClick: (String) -> Unit = {},
) {
    Column {
        names.forEachIndexed { index, name ->
            Text(name, Modifier.keepsFocus(isFirst = index == 0).clickable { onClick(name) })
        }
    }
}

class ScreenTransitionsTest :
    FunSpec({
        test("the direction follows what is opened and closed") {
            ScreenChange.of(screen("home"), screen("home", "show")) shouldBe ScreenChange.OPEN
            ScreenChange.of(screen("home", "show", "episode"), screen("home", "show")) shouldBe ScreenChange.CLOSE
            ScreenChange.of(screen("home", "show", "episode"), screen("home")) shouldBe ScreenChange.CLOSE
            ScreenChange.of(screen("libraries", "movies"), screen("libraries", "shows")) shouldBe ScreenChange.SWITCH
            ScreenChange.of(screen("home", "show"), screen("search", tab = Routes.Search)) shouldBe ScreenChange.SWITCH
            val stored = OpenScreen("movies", listOf("libraries", "movies"), Routes.Home, isContinued = true)
            ScreenChange.of(screen("libraries", "title"), stored) shouldBe ScreenChange.CONTINUE
            ScreenChange.of(screen("libraries"), stored) shouldBe ScreenChange.OPEN
            ScreenChange.of(screen("home"), screen("home", "player")) shouldBe ScreenChange.START_PLAYER
            ScreenChange.of(screen("home", "player"), screen("home")) shouldBe ScreenChange.END_PLAYER
        }

        test("beside the list of the settings its pages only fade, and what is below them opens and closes") {
            fun page(vararg keys: String) = screen(*keys, tab = Routes.Settings, isBesideList = true)
            ScreenChange.of(page("account"), page("playback")) shouldBe ScreenChange.FADE
            ScreenChange.of(page("integrations", "webhook"), page("playback")) shouldBe ScreenChange.FADE
            ScreenChange.of(page("integrations"), page("integrations", "webhook")) shouldBe ScreenChange.OPEN
            ScreenChange.of(page("integrations", "webhook"), page("integrations")) shouldBe ScreenChange.CLOSE
            ScreenChange.of(screen("home"), page("account")) shouldBe ScreenChange.SWITCH
            ScreenChange.of(page("account"), screen("home")) shouldBe ScreenChange.SWITCH
        }

        test("a screen that leaves is still drawn but doesn't get the keys anymore") {
            val clicks = mutableListOf<String>()
            var starts = 0
            ScreenFixture(
                screens = mapOf(
                    "home" to {
                        LaunchedEffect(Unit) { starts++ }
                        Buttons("Show", "Movie") { clicks += it }
                    },
                    "show" to { Buttons("Play") { clicks += it } },
                ),
            ).use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Movie"
                screen.current = "show"
                screen.advance(100.milliseconds)
                screen.names shouldContain "Movie"
                screen.focused shouldBe "Play"
                screen.advance(500.milliseconds)
                screen.names shouldNotContain "Movie"
                starts shouldBe 1

                screen.open("home")
                screen.focused shouldBe "Movie"
                screen.press(Key.DirectionCenter)
                clicks shouldBe listOf("Movie")
            }
        }

        test("a screen that is opened again before it is gone goes on") {
            var starts = 0
            var state = 0
            ScreenFixture(
                screens = mapOf(
                    "home" to {
                        var count by rememberSaveable { mutableIntStateOf(0) }
                        LaunchedEffect(Unit) { starts++ }
                        state = count
                        Buttons("Count") { count++ }
                    },
                    "show" to { Buttons("Play") },
                ),
            ).use { screen ->
                screen.press(Key.DirectionCenter)
                screen.current = "show"
                screen.advance(60.milliseconds)
                screen.open("home")
                screen.focused shouldBe "Count"
                screen.names shouldNotContain "Play"
                starts shouldBe 1
                state shouldBe 1

                screen.open("show")
                screen.open("home")
                starts shouldBe 2
                state shouldBe 1
            }
        }

        test("back leads to where the focus starts and then to the tabs") {
            var backs by mutableIntStateOf(0)
            var hasScrolled by mutableStateOf(false)
            ScreenFixture {
                val keyFocus = LocalKeyFocus.current
                LaunchedEffect(backs) { if (backs > 0) keyFocus.goBack { hasScrolled = true } }
                Buttons("First", "Second", "Third")
            }.use { screen ->
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Third"
                backs++
                screen.advance(600.milliseconds)
                hasScrolled shouldBe true
                screen.focused shouldBe "First"
                backs++
                screen.advance(600.milliseconds)
                screen.focused shouldBe "Home"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "First"
            }
        }

        test("the tabs only cover the screen while they have the focus, which keeps its size") {
            ScreenFixture { Buttons("First") }.use { screen ->
                val closed = screen.boundsOf("Home").width
                val content = screen.boundsOf("First")
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Home"
                (screen.boundsOf("Home").width > closed) shouldBe true
                screen.boundsOf("First") shouldBe content
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "First"
                screen.boundsOf("Home").width shouldBe closed
            }
        }
    })
