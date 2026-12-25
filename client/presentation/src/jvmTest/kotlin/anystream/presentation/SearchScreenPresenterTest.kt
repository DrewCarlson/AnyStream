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
package anystream.presentation

import anystream.client.json
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.Genre
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.models.UserMediaState
import anystream.models.api.SearchResponse
import anystream.presentation.media.MediaCardAction.SetWatched
import anystream.presentation.search.BrowsedLibrary
import anystream.presentation.search.SearchResult
import anystream.presentation.search.SearchResultType
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.search.SearchScreenModel.State
import anystream.presentation.search.SearchScreenPresenter
import anystream.presentation.search.SearchScreenProps
import anystream.presentation.search.SearchSession
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow

class SearchScreenPresenterTest :
    FunSpec({
        test("only the last of several quick changes is searched") {
            val server = FakeServer()
            server.bodies["/api/search"] = { results("alien") }
            presentSearch(server) { models ->
                models.value().state shouldBe State.Idle
                listOf("a", "al", " alien ").forEach { models.value().onQueryChanged(it) }
                models.awaitModel<SearchScreenModel> { it.state == State.Loading }.query shouldBe " alien "
                models.awaitResults("alien")
            }
            server.searches() shouldContainExactly listOf("alien")
        }

        test("results stay visible while the query is refined and disappear when it is cleared") {
            val server = FakeServer()
            server.bodies["/api/search"] = { results("alien") }
            presentSearch(server) { models ->
                models.value().onQueryChanged("alien")
                models.awaitResults("alien").isSearching shouldBe false

                val refined = CompletableDeferred<String>()
                server.bodies["/api/search"] = { refined.await() }
                models.value().onQueryChanged("aliens")
                models.awaitModel<SearchScreenModel> { it.isSearching }.state shouldBe State.Loaded(response("alien"), "alien")
                refined.complete(results("aliens"))
                models.awaitResults("aliens")

                models.value().onQueryChanged("")
                models.awaitModel<SearchScreenModel> { it.state == State.Idle }
                models.value().onQueryChanged("b")
                models.awaitModel<SearchScreenModel> { it.query == "b" }.state shouldBe State.Loading
            }
        }

        test("a search without matches reports no results") {
            val server = FakeServer()
            server.bodies["/api/search"] = { json.encodeToString(SearchResponse()) }
            presentSearch(server) { models ->
                models.value().onQueryChanged("alien")
                models.awaitModel<SearchScreenModel> { it.state == State.NoResults("alien") }
            }
        }

        test("search recovers from a failure when retried") {
            val server = FakeServer()
            presentSearch(server) { models ->
                models.value().onQueryChanged("alien")
                val failed = models.awaitModel<SearchScreenModel> { it.state is State.LoadingFailed }
                server.bodies["/api/search"] = { results("alien") }
                (failed.state as State.LoadingFailed).onRetry()
                models.awaitResults("alien")
            }
        }

        test("a search that only finds people has results") {
            val server = FakeServer()
            server.bodies["/api/search"] =
                { json.encodeToString(SearchResponse(people = listOf(Person(TagId("person"), "Some One", null)))) }
            presentSearch(server) { models ->
                models.value().onQueryChanged("some")
                models.awaitModel<SearchScreenModel> { it.state is State.Loaded }
            }
        }

        test("a result changes at once and is undone with a message when that fails") {
            val people = listOf(Person(TagId("person"), "Some One", null))

            fun response(unwatchedCount: Int) =
                SearchResponse(
                    tvShows = listOf(SearchResponse.TvShowResult(show("alien"), 1)),
                    userStates = mapOf(MetadataId("alien") to UserMediaState(unwatchedCount = unwatchedCount)),
                    people = people,
                )

            fun SearchScreenModel.unwatchedCount() =
                (state as? State.Loaded)
                    ?.groups
                    ?.flatMap { it.results }
                    ?.firstNotNullOfOrNull { (it as? SearchResult.Title)?.card?.state?.unwatchedCount }

            val server = FakeServer()
            server.bodies["/api/search"] = { json.encodeToString(response(3)) }
            presentSearch(server) { models ->
                models.value().onQueryChanged("alien")
                models.awaitModel<SearchScreenModel> { it.unwatchedCount() == 3 }
                val watched = SetWatched(MetadataId("alien"), true)
                models.value().onChange(watched)
                models.awaitModel<SearchScreenModel> { it.unwatchedCount() == 3 && it.message != null }.onMessageShown()

                val saved = CompletableDeferred<String>()
                server.bodies["/api/media/alien/watched"] = { saved.await() }
                models.value().onChange(watched)
                val changed = models.awaitModel<SearchScreenModel> { it.unwatchedCount() == 0 }
                (changed.state as State.Loaded).results.people shouldBe people
                server.bodies["/api/search"] = { json.encodeToString(response(1)) }
                saved.complete("")
                models.awaitModel<SearchScreenModel> { it.unwatchedCount() == 1 }.message shouldBe null
            }
        }

        test("the kind with the best match is listed first") {
            fun search(query: String) =
                State.Loaded(
                    SearchResponse(
                        tvShows = listOf(SearchResponse.TvShowResult(show("The Aliens"), 1)),
                        people = listOf(Person(TagId("person"), "Alien Smith", null)),
                        collections = listOf(MediaCollection(CollectionId("a"), "Alien", CollectionType.CUSTOM)),
                    ),
                    query,
                )

            fun typesFor(query: String) = search(query).groups.map { it.type }

            typesFor("alien") shouldContainExactly listOf(SearchResultType.COLLECTIONS, SearchResultType.PEOPLE, SearchResultType.SHOWS)
            typesFor("the") shouldContainExactly listOf(SearchResultType.SHOWS, SearchResultType.COLLECTIONS, SearchResultType.PEOPLE)
            search("alien").bestMatch?.name shouldBe "Alien"
            search("aliens").bestMatch?.name shouldBe "The Aliens"
            search("something else").bestMatch shouldBe null
        }

        test("only a search that was used is offered again") {
            val server = FakeServer()
            server.bodies["/api/search"] = { results("alien") }
            presentSearch(server) { models ->
                models.value().onSearchUsed()
                models.value().onQueryChanged(" alien ")
                models.awaitResults("alien").recentSearches shouldBe emptyList()
                models.value().onSearchUsed()
                models.awaitModel<SearchScreenModel> { it.recentSearches == listOf("alien") }.onClearRecentSearches()
                models.awaitModel<SearchScreenModel> { it.recentSearches.isEmpty() }
            }
        }

        test("some genres of movies and shows are offered before something is typed") {
            val genre = Genre(TagId("drama"), "Drama", null)
            val server = FakeServer()
            val library = server.libraries.single()
            server.libraries += Library(LibraryId("music"), MediaKind.MUSIC, "Music")
            server.bodies["/api/library/${library.id.value}/filters"] = { json.encodeToString(LibraryFilters(listOf(genre))) }
            val client = server.client()
            client.library.getLibraries()
            var opened: Pair<LibraryId, TagId>? = null
            val props = SearchScreenProps(SearchSession(), server.changes(client), onOpenGenre = { id, tag -> opened = id to tag })
            val presenter = SearchScreenPresenter(client)
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<SearchScreenModel> { it.libraries == listOf(BrowsedLibrary(library, listOf(genre))) }
                model.onGenreClicked(library.id, genre.id)
                opened shouldBe (library.id to genre.id)
            }
        }
    })

private suspend fun presentSearch(
    server: FakeServer,
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val presenter = SearchScreenPresenter(server.client())
    val props = SearchScreenProps(SearchSession(), server.changes())
    present({ presenter.model(props) }, block)
}

private fun StateFlow<Any>.value() = value as SearchScreenModel

private suspend fun StateFlow<Any>.awaitResults(show: String): SearchScreenModel =
    awaitModel { it.state == State.Loaded(response(show), show) && !it.isSearching }

internal fun FakeServer.searches() = requests.filter { it.url.encodedPath == "/api/search" }.map { it.url.parameters["query"] }

private fun response(show: String) = SearchResponse(tvShows = listOf(SearchResponse.TvShowResult(show(show), 1)))

internal fun results(show: String): String = json.encodeToString(response(show))
