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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import anystream.models.MediaLinkId
import anystream.presentation.app.AppUiModel
import anystream.presentation.core.ScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.routing.Routes
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.minutes

private object Screen : ScreenModel

private val player = VideoPlayerModel(MediaLinkId("file"), playlistId = null, onClose = {}, onPlayEpisode = {}, onPlayOther = {})

private fun uiModel(
    vararg keys: String,
    screen: ScreenModel = Screen,
    otherTabs: Set<String> = emptySet(),
) = AppUiModel(
    screen = screen,
    showTabs = false,
    selectedTab = Routes.Home,
    screenKeys = keys.toList(),
    openScreenKeys = keys.toSet() + otherTabs,
    onSelectTab = {},
    navigate = {},
    replace = {},
    goBack = { false },
)

class KeepScreenStatesTest :
    FunSpec({
        test("open screens keep their state and closed ones forget it") {
            runTest {
                var model by mutableStateOf(uiModel("home"))
                var scrollPosition by mutableIntStateOf(0)
                val shown = backgroundScope.launchMolecule(RecompositionMode.Immediate) {
                    val current = model
                    var position = -1
                    rememberScreenStates(current.openScreenKeys).SaveableStateProvider(current.openScreen().key) {
                        var state by rememberSaveable { mutableIntStateOf(0) }
                        if (scrollPosition > 0) {
                            state = scrollPosition
                            scrollPosition = 0
                        }
                        position = state
                    }
                    current.screenKeys to position
                }

                suspend fun open(
                    next: AppUiModel,
                    scrollTo: Int = 0,
                ): Int {
                    Snapshot.withMutableSnapshot {
                        model = next
                        scrollPosition = scrollTo
                    }
                    return withTimeout(1.minutes) { shown.first { it.first == next.screenKeys } }.second
                }

                open(uiModel("home", "show"))
                open(uiModel("home"), scrollTo = 7)
                open(uiModel("home", "show"), scrollTo = 3)
                open(uiModel("home", "show", "player", screen = player))
                open(uiModel("home", "show")) shouldBe 3
                open(uiModel("search", otherTabs = setOf("home", "show"))) shouldBe 0
                open(uiModel("home", "show")) shouldBe 3
                open(uiModel("home")) shouldBe 7
                open(uiModel("home", "show")) shouldBe 0
            }
        }
    })
