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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.MetadataId
import anystream.models.api.NewEpisode
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.milliseconds

private val today = LocalDate(2026, 1, 1)

private fun phone(content: @Composable () -> Unit) =
    ScreenFixture(390, 1200, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

class NewEpisodesScreenTest :
    FunSpec({
        test("without new episodes the shows that are watched can be followed") {
            val changes = mutableListOf<Boolean>()
            val model = NewEpisodesScreenModel(emptyList(), followsWatched = false, onSetFollowsWatched = { changes += it })
            phone { NewEpisodesScreen(model, today, {}, {}) }.use { it.click("Follow shows you watch") }
            changes shouldBe listOf(true)
            phone { NewEpisodesScreen(model.copy(followsWatched = true), today, {}, {}) }.use { screen ->
                screen.names shouldNotContain "Follow shows you watch"
                screen.click("More")
                screen.names shouldContain "Follow shows you watch"
                screen.click("Follow shows you watch")
            }
            changes shouldBe listOf(true, false)
        }

        test("the days have other names after midnight") {
            val arrivedAt = today.atTime(12, 0).toInstant(TimeZoneContext.System.currentTimeZone(), TransitionHandler.USE_OFFSET_BEFORE)
            val episode = NewEpisode(MetadataId("episode"), "Pilot", MetadataId("show"), "Show", arrivedAt = arrivedAt)
            val model = NewEpisodesScreenModel(listOf(episode), followsWatched = true)
            var day by mutableStateOf(today)
            phone { NewEpisodesScreen(model, day, {}, {}) }.use { screen ->
                screen.names shouldContain "Today"
                day = today.plus(1, DateTimeUnit.DAY)
                screen.advance(500.milliseconds)
                screen.names shouldNotContain "Today"
                screen.names shouldContain "Yesterday"
            }
        }
    })
