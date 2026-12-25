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
package anystream.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.MusicAlbum
import anystream.presentation.home.HomeSection
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.ui.ScreenFixture
import anystream.ui.card
import anystream.ui.featuredHomeModel
import anystream.ui.homeModel
import anystream.ui.settings.HomeSettingsScreen
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.flow.emptyFlow
import kotlin.math.abs
import kotlin.math.floor

class HomeScreenTest :
    FunSpec({
        test("the menu of a card opens with its key and from the actions of a screen reader") {
            ScreenFixture(isTelevision = false) { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.names.none { it.startsWith("More options") }.shouldBeTrue()
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Watching 1"
                screen.press(Key.Menu)
                screen.names shouldContain "Mark as watched"
                screen.click("Mark as watched")
                screen.names shouldNotContain "Mark as watched"

                val actions = screen
                    .node("Watching 2")
                    .config
                    .getOrNull(SemanticsActions.CustomActions)
                    .orEmpty()
                actions.single().run {
                    label shouldBe "More options"
                    action()
                }
                screen.press(Key.ShiftLeft)
                screen.names shouldContain "Mark as watched"
            }
        }

        test("what is at the top isn't repeated below, except on TVs") {
            val featured = homeModel.sections
                .first()
                .cards
                .first()
            val model = homeModel.copy(featured = featured)
            ScreenFixture(isTelevision = false) { HomeScreen(model, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.names.count { it == featured.title } shouldBe 1
                screen.names shouldContain "Watching 2"
            }
            ScreenFixture { HomeScreen(model, {}, {}, {}, emptyFlow()) }.use { it.focused shouldStartWith featured.title }

            val onlyFeatured = listOf(HomeSection("Continue watching", listOf(featured), isWatching = true))
            onlyFeatured.withoutFeatured(featured) shouldBe emptyList()
            onlyFeatured.withoutFeatured(featuredHomeModel.featured) shouldBe onlyFeatured
        }

        test("cards of different kinds are equally high") {
            val section = HomeSection(
                title = "Recently added",
                cards = listOf(card("Film")),
                albums = listOf(MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")),
                books = listOf(Book(MetadataId("book"), "Book", "Author")),
            )
            // On a TV the one with the focus is larger.
            ScreenFixture(isTelevision = false) { HomeScreen(homeModel.copy(sections = listOf(section)), {}, {}, {}, emptyFlow()) }
                .use { screen ->
                    val heights = listOf("Film", "Album, Artist", "Book, Author").map { screen.boundsOf(it).height }
                    withClue(heights) { heights.all { abs(it - heights.first()) <= 1f }.shouldBeTrue() }
                }
        }

        test("the last card in sight is always cut off") {
            (320..1400 step 7).forEach { available ->
                val width = peekingWidth(120.dp, 12.dp, available.dp)
                val count = available.dp / (width + 12.dp)
                withClue("$available: $width") {
                    (count - floor(count) in 0.24f..0.76f).shouldBeTrue()
                    (width in 90.dp..150.dp).shouldBeTrue()
                }
            }
        }

        test("the kinds of new titles are chosen below their row") {
            var rows by mutableStateOf(HomeRowType.entries.map { HomeRow(it.id, it.title) })
            ScreenFixture(isTelevision = false) {
                HomeSettingsScreen(HomeSettingsScreenModel.Loaded(rows, onRowsChange = { rows = it }), onBackClick = {})
            }.use { screen ->
                fun isHidden(type: HomeRowType) = rows.single { it.id == type.id }.isHidden
                screen.names shouldNotContain HomeRowType.RECENTLY_ADDED_MOVIES.title
                screen.click("Music")
                isHidden(HomeRowType.RECENTLY_ADDED_MUSIC) shouldBe true
                isHidden(HomeRowType.RECENTLY_ADDED_MOVIES) shouldBe false
                // What was only hidden by default is stored with the first change.
                isHidden(HomeRowType.UNFINISHED_SHOWS) shouldBe true
                screen.click("Recently added")
                screen.names shouldNotContain "Music"
                isHidden(HomeRowType.RECENTLY_ADDED_MOVIES) shouldBe true
            }
        }
    })
