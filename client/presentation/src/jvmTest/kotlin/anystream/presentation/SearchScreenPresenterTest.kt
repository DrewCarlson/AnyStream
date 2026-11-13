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
import anystream.models.api.SearchResponse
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
                models.awaitModel<SearchScreenModel> { it.isSearching }.state shouldBe State.Loaded(response("alien"))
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
    })

private suspend fun presentSearch(
    server: FakeServer,
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val presenter = SearchScreenPresenter(server.client())
    val props = SearchScreenProps(SearchSession())
    present({ presenter.model(props) }, block)
}

private fun StateFlow<Any>.value() = value as SearchScreenModel

private suspend fun StateFlow<Any>.awaitResults(show: String): SearchScreenModel =
    awaitModel { it.state == State.Loaded(response(show)) && !it.isSearching }

internal fun FakeServer.searches() = requests.filter { it.url.encodedPath == "/api/search" }.map { it.url.parameters["query"] }

private fun response(show: String) = SearchResponse(tvShows = listOf(SearchResponse.TvShowResult(show(show), 1)))

internal fun results(show: String): String = json.encodeToString(response(show))
