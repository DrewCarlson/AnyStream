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
package anystream.presentation

import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.UserMediaState
import anystream.models.api.MoviesResponse
import anystream.models.api.TvShowsResponse
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.LibraryScreenPresenter
import anystream.presentation.library.LibraryScreenProps
import anystream.presentation.library.LibrarySession
import anystream.presentation.library.Paging
import anystream.presentation.library.countLabel
import anystream.presentation.library.sorts
import anystream.presentation.media.MediaCardAction.SetWatched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
private val shows = Library(LibraryId("shows"), MediaKind.TV, "Shows")
private const val PATH = "/api/library/movies"

private fun movie(id: String) =
    Movie(
        id = MetadataId(id),
        title = id,
        overview = "",
        tmdbId = 1,
        imdbId = null,
        runtime = 90.minutes,
        releaseDate = null,
        createdAt = Instant.fromEpochSeconds(0),
        contentRating = null,
    )

private fun page(
    ids: List<String>,
    total: Int = ids.size,
): String =
    json.encodeToString(
        MoviesResponse(
            movies = ids.map(::movie),
            mediaLinks = emptyMap(),
            total = total,
            offset = 0,
            limit = 0,
            userStates = ids.associate { MetadataId(it) to UserMediaState() },
        ),
    )

private fun LibraryScreenModel.Loaded.titles() = mediaItems.map { it.contentTitle }

private suspend fun presentLibrary(
    server: FakeServer,
    library: Library = movies,
    session: LibrarySession = LibrarySession(),
    block: suspend (StateFlow<Any>) -> Unit,
) {
    server.libraries = listOf(library)
    val presenter = LibraryScreenPresenter(server.client())
    val props = LibraryScreenProps(library.id, server.changes(), session)
    present({ presenter.model(props) }, block)
}

private fun browsableServer() =
    FakeServer(stored = listOf(movies)).apply {
        bodies[PATH] = { page(listOf("a", "b")) }
        bodies["$PATH/filters"] = { json.encodeToString(LibraryFilters(decades = listOf(1990))) }
    }

class LibraryScreenPresenterTest :
    FunSpec({
        test("titles stay visible until those for another choice were loaded") {
            val server = browsableServer()
            presentLibrary(server) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                loaded.filters?.decades shouldBe listOf(1990)

                val filtered = CompletableDeferred<String>()
                server.bodies[PATH] = { filtered.await() }
                val query = LibraryQuery(LibrarySort.RATING, decade = 1990, watched = false)
                loaded.onQueryChange(query)
                val waiting = models.awaitModel<LibraryScreenModel.Loaded> { it.query == query }
                waiting.titles() shouldContainExactly listOf("a", "b")
                waiting.loadedQuery shouldBe LibraryQuery()

                filtered.complete(page(listOf("b")))
                val result = models.awaitModel<LibraryScreenModel.Loaded> { it.loadedQuery == query }
                result.titles() shouldContainExactly listOf("b")
                result.total shouldBe 1
            }
            val request = server.requests
                .last { it.url.encodedPath == PATH }
                .url.parameters
            request["sort"] shouldBe "RATING"
            request["decade"] shouldBe "1990"
            request["watched"] shouldBe "false"
        }

        test("a choice that can't be loaded is undone with a message") {
            val server = browsableServer()
            presentLibrary(server) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                server.bodies.remove(PATH)
                loaded.onQueryChange(LibraryQuery(watched = true))
                val undone = models.awaitModel<LibraryScreenModel.Loaded> { it.message != null && it.query == LibraryQuery() }
                undone.titles() shouldContainExactly listOf("a", "b")
            }
        }

        test("more titles are added to the list and loaded together when coming back") {
            val server = browsableServer()
            val session = LibrarySession()
            val ids = List(150) { "movie-$it" }
            server.bodies[PATH] = { page(ids.take(120), total = 150) }
            presentLibrary(server, session = session) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                loaded.total shouldBe 150
                loaded.paging shouldBe Paging.READY

                server.bodies.remove(PATH)
                loaded.onLoadMore()
                val failed = models.awaitModel<LibraryScreenModel.Loaded> { it.paging == Paging.FAILED }

                // One moved to the second page because another title was added in between.
                server.bodies[PATH] = { page(ids.drop(119), total = 150) }
                failed.onLoadMore()
                models.awaitModel<LibraryScreenModel.Loaded> { it.paging == Paging.COMPLETE }.titles() shouldContainExactly ids
            }
            server.requests
                .last { it.url.encodedPath == PATH }
                .url.parameters["offset"] shouldBe "120"

            server.bodies[PATH] = { page(ids, total = 150) }
            presentLibrary(server, session = session) { models ->
                models.awaitModel<LibraryScreenModel.Loaded>()
            }
            server.requests
                .last { it.url.encodedPath == PATH }
                .url.parameters["limit"] shouldBe "150"
        }

        test("a title leaves the unwatched ones as soon as it is marked") {
            val server = browsableServer()
            val saved = CompletableDeferred<String>()
            server.bodies["/api/media/a/watched"] = { saved.await() }
            presentLibrary(server) { models ->
                models.awaitModel<LibraryScreenModel.Loaded>().onQueryChange(LibraryQuery(watched = false))
                val unwatched = models.awaitModel<LibraryScreenModel.Loaded> { it.loadedQuery.watched == false }
                unwatched.onChange(SetWatched(MetadataId("a"), true))
                val changed = models.awaitModel<LibraryScreenModel.Loaded> { it.titles() == listOf("b") }
                changed.total shouldBe 1

                saved.completeExceptionally(IllegalStateException("offline"))
                models.awaitModel<LibraryScreenModel.Loaded> { it.message != null && it.total == 2 }
            }
        }

        test("an older server lists titles without choices") {
            val server = browsableServer()
            server.bodies.remove("$PATH/filters")
            server.bodies[PATH] = { json.encodeToString(MoviesResponse(listOf(movie("a")), emptyMap(), 1, 0, 0)) }
            presentLibrary(server) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                loaded.filters.shouldBeNull()
                loaded.cards
                    .single()
                    .actions
                    .shouldBeEmpty()
            }
        }

        test("shows are loaded in pages like movies") {
            fun page(vararg names: String) = json.encodeToString(TvShowsResponse(names.map(::show), emptyList(), total = 3))
            val server = FakeServer(stored = listOf(shows))
            server.bodies["/api/library/shows"] = { page("a", "b") }
            presentLibrary(server, shows) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                loaded.total shouldBe 3
                loaded.paging shouldBe Paging.READY
                server.bodies["/api/library/shows"] = { page("c") }
                loaded.onLoadMore()
                models.awaitModel<LibraryScreenModel.Loaded> { it.paging == Paging.COMPLETE }.titles() shouldContainExactly
                    listOf("a", "b", "c")
            }
            server.requests
                .last { it.url.encodedPath == "/api/library/shows" }
                .url.parameters["offset"] shouldBe "2"
        }

        test("shows of an older server come all at once and can only be marked when they have episodes") {
            val server = FakeServer(stored = listOf(shows))
            server.bodies["/api/library/shows"] = {
                json.encodeToString(
                    TvShowsResponse(
                        tvShows = listOf(show("a"), show("b"), show("c")),
                        mediaLinks = emptyList(),
                        userStates = mapOf(
                            MetadataId("a") to UserMediaState(),
                            MetadataId("b") to UserMediaState(unwatchedCount = 2),
                            MetadataId("c") to UserMediaState(unwatchedCount = 0),
                        ),
                    ),
                )
            }
            presentLibrary(server, shows) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                loaded.paging shouldBe Paging.COMPLETE
                loaded.cards.map { it.actions } shouldContainExactly listOf(
                    emptyList(),
                    listOf(SetWatched(MetadataId("b"), true)),
                    listOf(SetWatched(MetadataId("c"), false)),
                )
            }
        }

        test("titles are counted by their kind and only movies are sorted by length") {
            movies.countLabel(1) shouldBe "1 movie"
            shows.countLabel(0) shouldBe "0 shows"
            movies.countLabel(12345) shouldBe "12,345 movies"
            movies.sorts() shouldContain LibrarySort.RUNTIME
            shows.sorts() shouldNotContain LibrarySort.RUNTIME
        }
    })
