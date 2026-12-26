/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrderOption
import anystream.models.api.EpisodeOrderSource
import anystream.presentation.media.EpisodeOrderChoice
import anystream.presentation.media.EpisodeOrdersModel
import anystream.ui.media.MediaScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlin.time.Duration.Companion.milliseconds

class EpisodeOrdersTest :
    FunSpec({
        test("an order is chosen with the remote, which stays there while the episodes are moved") {
            val done = mutableListOf<String>()

            fun choice(
                id: String,
                isSelected: Boolean = false,
            ) = EpisodeOrderChoice(
                option = EpisodeOrderOption(id, id, EpisodeOrderKind.OTHER, "tvdb", 2, 20),
                name = id,
                detail = "2 seasons, 20 episodes",
                isSelected = isSelected,
            )
            val automatic = EpisodeOrderChoice(null, "Automatic", "Based on your file names", isSelected = false)
            val orders = EpisodeOrdersModel(
                choices = listOf(automatic, choice("Default", isSelected = true), choice("DVD")),
                sources = listOf(EpisodeOrderSource("tvdb", "Thanks", "https://thetvdb.com")),
                onChoose = { done += it.name },
                onMatchFiles = { done += "match" },
            )
            var model by mutableStateOf(movieModel)
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                model = model.copy(episodeOrders = orders)
                screen.advance(600.milliseconds)
                screen.focused shouldStartWith "Default"
                screen.names shouldContain "Thanks\nthetvdb.com"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("DVD")

                val moved = listOf(automatic, choice("Default"), choice("DVD", isSelected = true))
                model = model.copy(episodeOrders = orders.copy(choices = moved, isUpdating = true))
                screen.advance(600.milliseconds)
                screen.names shouldContain "Updating episodes…"
                screen.focused shouldStartWith "DVD"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Match files again"
                // Nothing else can be done meanwhile.
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("DVD")
                model = model.copy(episodeOrders = orders.copy(choices = moved))
                screen.advance(600.milliseconds)
                screen.press(Key.DirectionCenter)
                done.last() shouldBe "match"
                model =
                    model.copy(episodeOrders = orders.copy(choices = moved, message = "The files were matched again.", isMatched = true))
                screen.advance(600.milliseconds)
                screen.names shouldContain "The files were matched again."
                screen.focused shouldStartWith "Match files again"
                screen.press(Key.DirectionUp, times = 3)
                screen.focused shouldStartWith "Automatic"
            }
        }
    })
