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
package anystream.ui.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.models.UserMediaState
import anystream.models.api.SearchResponse
import anystream.presentation.releases.NewTitlesModel
import anystream.presentation.search.BrowsedLibrary
import anystream.presentation.search.SearchScreenModel
import anystream.routing.Routes
import anystream.ui.ScreenFixture
import anystream.ui.movie
import anystream.ui.requests.newTitles
import anystream.ui.settings.pages.textsOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Duration.Companion.seconds

private val movies = (1..8).map { movie("$it") }
private val results = SearchResponse(
    movies = movies,
    people = listOf(Person(TagId("person"), "Moviemaker", tmdbId = null)),
    userStates = movies.associate { it.id to UserMediaState() },
)

private fun phone(content: @Composable () -> Unit) =
    ScreenFixture(390, 1600, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

class SearchScreenTest :
    FunSpec({
        test("the best match is above the first results of each kind, all of them are one step away") {
            val opened = mutableListOf<MetadataId>()
            val model = SearchScreenModel("movie 2", SearchScreenModel.State.Loaded(results, "movie 2"))
            phone { SearchScreen(model, { opened += it }, {}, {}, emptyFlow()) }.use { screen ->
                screen.names shouldContain "Best match"
                screen.names shouldContain "People"
                screen.names.count { it == "Movie 2" } shouldBe 1
                screen.names shouldNotContain "Movie 8"
                screen.click("Movie 2")
                opened shouldBe listOf(movies[1].id)

                screen.click("Show all: Movies")
                screen.names shouldContain "Movie 8"
                screen.names shouldNotContain "Best match"
                screen.names shouldNotContain "Moviemaker"

                screen.click("All")
                screen.names shouldContain "Moviemaker"
            }
        }

        test("something is said before typing when there are no genres") {
            val library = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            phone { SearchScreen(SearchScreenModel(libraries = listOf(BrowsedLibrary(library))), {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.names shouldContain "Find titles, music, books and people."
            }
        }

        test("results of one kind have no filters") {
            val state = SearchScreenModel.State.Loaded(SearchResponse(movies), "movie")
            phone { SearchScreen(SearchScreenModel("movie", state), {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.names shouldNotContain "All"
                screen.names shouldContain "Movie 8"
            }
        }

        test("a kind that is the only one left hides nothing else") {
            fun found(response: SearchResponse) =
                SearchScreenModel("movie", SearchScreenModel.State.Loaded(response, "movie"), newTitles = newTitles)
            var model by mutableStateOf(found(results))
            phone { SearchScreen(model, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.click("Show all: Movies")
                screen.names shouldNotContain "Not in your library"
                model = found(SearchResponse(movies))
                screen.advance(1.seconds)
                screen.names shouldNotContain "All"
                screen.names shouldContain "Not in your library"
                screen.names shouldContain "Dune: Prophecy"
                // The choice comes back with its chip.
                model = found(results)
                screen.advance(1.seconds)
                screen.names shouldContain "All"
                screen.names shouldNotContain "Moviemaker"
            }
        }

        test("titles that aren't in the library are below the results, also when nothing else was found") {
            val opened = mutableListOf<Routes>()
            var searched = 0
            val found = SearchScreenModel("dune", SearchScreenModel.State.Loaded(results, "dune"), newTitles = newTitles)
            listOf(found, found.copy(state = SearchScreenModel.State.NoResults("dune"))).forEach { model ->
                phone {
                    SearchScreen(
                        model = model.copy(onSearchUsed = { searched++ }),
                        onMediaClick = {},
                        onPlayMediaClick = {},
                        onPersonClick = {},
                        scrollToTopRequests = emptyFlow(),
                        onNewTitleClick = { opened += it.route },
                    )
                }.use { screen ->
                    screen.names shouldContain "Not in your library"
                    screen.textsOf("Dune: Prophecy") shouldContain "Show · Waiting for approval"
                    screen.names shouldNotContain "No results for \"dune\"."
                    screen.click("Dune")
                }
            }
            opened shouldBe List(2) { Routes.NewTitle("tmdb:movie:1") }
            searched shouldBe 2
        }

        test("the field says when it also finds what isn't in the library") {
            mapOf(false to "Search your library", true to "Search movies and more").forEach { (findsNewTitles, label) ->
                phone { SearchScreen(SearchScreenModel(findsNewTitles = findsNewTitles), {}, {}, {}, emptyFlow()) }.use { screen ->
                    screen.names.any { label in it } shouldBe true
                }
            }
        }

        test("only a search that is over says that nothing was found") {
            var retries = 0
            var titles by mutableStateOf(NewTitlesModel(null, isSearching = true, failure = null, onRetry = { retries++ }))
            phone {
                val model = SearchScreenModel("dune", SearchScreenModel.State.NoResults("dune"), newTitles = titles)
                SearchScreen(model, {}, {}, {}, emptyFlow())
            }.use { screen ->
                screen.names shouldContain "Searching…"
                screen.names shouldNotContain "No results for \"dune\"."
                titles = NewTitlesModel(null, isSearching = false, failure = "Couldn't search", onRetry = { retries++ })
                screen.advance(1.seconds)
                screen.click("Try again")
                retries shouldBe 1
                titles = NewTitlesModel(emptyList(), isSearching = false, failure = null, onRetry = {})
                screen.advance(1.seconds)
                screen.names shouldContain "No results for \"dune\"."
                screen.names shouldNotContain "Not in your library"
            }
        }

        test("screen readers can open the menu of a result") {
            val model = SearchScreenModel("movie", SearchScreenModel.State.Loaded(results, "movie"))
            phone { SearchScreen(model, {}, {}, {}, emptyFlow()) }.use { screen ->
                val actions = screen
                    .node("Movie 1")
                    .config
                    .getOrNull(SemanticsActions.CustomActions)
                    .orEmpty()
                actions.size shouldBeGreaterThan 0
                actions.first().action()
                screen.advance(1.seconds)
                screen.names shouldContain "Mark as watched"
            }
        }
    })
