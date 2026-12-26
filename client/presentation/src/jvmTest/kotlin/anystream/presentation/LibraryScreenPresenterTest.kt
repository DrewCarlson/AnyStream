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
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaCollection
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserMediaState
import anystream.models.VideoResolution
import anystream.models.api.CollectionBody
import anystream.models.api.CollectionFilter
import anystream.models.api.MoviesResponse
import anystream.models.api.RandomTitle
import anystream.models.api.TvShowsResponse
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.LibraryScreenPresenter
import anystream.presentation.library.LibraryScreenProps
import anystream.presentation.library.LibrarySession
import anystream.presentation.library.LibrarySessions
import anystream.presentation.library.Paging
import anystream.presentation.library.WatchedFilter
import anystream.presentation.library.countLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.sorts
import anystream.presentation.library.watchedFilter
import anystream.presentation.library.watchedFilters
import anystream.presentation.library.withWatched
import anystream.presentation.media.MediaCardAction.SetWatched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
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
    val client = server.client()
    val presenter = LibraryScreenPresenter(client)
    val props = LibraryScreenProps(library.id, server.changes(client), session)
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
                val loaded = models.awaitModel<LibraryScreenModel.Loaded> { it.filters != null }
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

        test("titles don't wait for the filters") {
            val server = browsableServer()
            val filters = CompletableDeferred<String>()
            server.bodies["$PATH/filters"] = { filters.await() }
            presentLibrary(server) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                loaded.titles() shouldContainExactly listOf("a", "b")
                loaded.filters.shouldBeNull()
                filters.complete(json.encodeToString(LibraryFilters(decades = listOf(1990))))
                models.awaitModel<LibraryScreenModel.Loaded> { it.filters?.decades == listOf(1990) }
            }
        }

        test("something to play is chosen with the filters of the library") {
            val server = browsableServer()
            server.bodies["/api/home/random"] = { json.encodeToString(RandomTitle()) }
            presentLibrary(server) { models ->
                models.awaitModel<LibraryScreenModel.Loaded>().onQueryChange(LibraryQuery(decade = 1990))
                val filtered = models.awaitModel<LibraryScreenModel.Loaded> { it.loadedQuery.decade == 1990 }
                filtered.onPlaySomething()
                models.awaitModel<LibraryScreenModel.Loaded> { it.message != null }.message shouldBe
                    "You've already watched everything here."
            }
            val request = server.requests
                .single { it.url.encodedPath == "/api/home/random" }
                .url.parameters
            request["libraryId"] shouldBe "movies"
            request["decade"] shouldBe "1990"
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

        test("a letter loads everything up to its first title at once") {
            val server = browsableServer()
            val ids = List(1000) { "movie-$it" }
            server.bodies["$PATH/letters"] = { """{"A":0,"T":700}""" }
            server.bodies[PATH] = { page(ids.take(120), total = 1000) }
            presentLibrary(server) { models ->
                models.awaitModel<LibraryScreenModel.Loaded> { it.letters == null }
                val loaded = models.awaitModel<LibraryScreenModel.Loaded> { !it.letters.isNullOrEmpty() }
                loaded.letters shouldBe mapOf("A" to 0, "T" to 700)
                server.bodies[PATH] = { page(ids.subList(120, 820), total = 1000) }
                loaded.onJumpTo(700)
                val jumped = models.awaitModel<LibraryScreenModel.Loaded> { it.mediaItems.size > 120 }
                jumped.titles() shouldContainExactly ids.take(820)
                jumped.onQueryChange(LibraryQuery(LibrarySort.ADDED))
                models.awaitModel<LibraryScreenModel.Loaded> { it.loadedQuery.sort == LibrarySort.ADDED && it.letters?.isEmpty() == true }
            }
            val jump = server.requests.first { it.url.encodedPath == PATH && it.url.parameters["offset"] == "120" }
            jump.url.parameters["limit"] shouldBe "700"
        }

        test("a small library has no letters") {
            val server = browsableServer()
            presentLibrary(server) { it.awaitModel<LibraryScreenModel.Loaded>().letters shouldBe emptyMap() }
            server.requests.none { it.url.encodedPath == "$PATH/letters" } shouldBe true
        }

        test("the last choice that could be loaded is restored") {
            val server = browsableServer()
            val selections = server.client().librarySelections
            val user = UserId("user")
            val query = LibraryQuery(LibrarySort.LAST_WATCHED, isStarted = true)
            presentLibrary(server, session = LibrarySessions(selections, user)[movies.id]) { models ->
                models.awaitModel<LibraryScreenModel.Loaded>().onQueryChange(query)
                val chosen = models.awaitModel<LibraryScreenModel.Loaded> { it.loadedQuery == query }
                server.bodies.remove(PATH)
                chosen.onQueryChange(LibraryQuery())
                models.awaitModel<LibraryScreenModel.Loaded> { it.message != null && it.query == query }
            }
            server.bodies[PATH] = { page(listOf("a")) }
            presentLibrary(server, session = LibrarySessions(selections, user)[movies.id]) { models ->
                models.awaitModel<LibraryScreenModel.Loaded>().query shouldBe query
            }
            LibrarySessions(selections, UserId("other"))[movies.id].query shouldBe LibraryQuery()
        }

        test("only one of unwatched, started and watched is chosen") {
            val unwatched = LibraryQuery(decade = 1990).withWatched(WatchedFilter.UNWATCHED)
            val started = unwatched.withWatched(WatchedFilter.STARTED)
            started shouldBe LibraryQuery(decade = 1990, isStarted = true)
            started.watchedFilter shouldBe WatchedFilter.STARTED
            started.withWatched(null) shouldBe LibraryQuery(decade = 1990)
            LibraryFilters().watchedFilters(null).map { it.second } shouldBe listOf("All", "Unwatched", "Watched")
            LibraryFilters(hasMoreFilters = true).watchedFilters(null).map { it.second } shouldBe
                listOf("All", "Unwatched", "Started", "Watched")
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
            // Older servers would sort by the title.
            shows.sorts() shouldNotContain LibrarySort.MY_RATING
            shows.sorts(LibraryFilters(hasCollections = true)) shouldContain LibrarySort.MY_RATING
            movies.sorts(LibraryFilters(hasMoreFilters = true)).run {
                this shouldContain LibrarySort.LAST_WATCHED
                this shouldNotContain LibrarySort.EPISODE_ADDED
            }
            shows.sorts() shouldNotContain LibrarySort.LAST_WATCHED
            shows.sorts(LibraryFilters(hasMoreFilters = true)) shouldContain LibrarySort.EPISODE_ADDED
        }

        test("what is filtered can be kept as a collection by those who manage the library") {
            val server = browsableServer()
            server.bodies["$PATH/filters"] = { json.encodeToString(LibraryFilters(hasCollections = true)) }
            server.bodies["/api/collections"] = {
                json.encodeToString(MediaCollection(CollectionId("new"), "Best in 4K", CollectionType.SMART))
            }
            presentLibrary(server) { models ->
                val loaded = models.awaitModel<LibraryScreenModel.Loaded>()
                loaded.onSaveAsCollection.shouldBeNull()
                loaded.onQueryChange(LibraryQuery(minRating = 80, resolution = VideoResolution.UHD, addedWithin = 30))
                models.awaitModel<LibraryScreenModel.Loaded> { it.query.filterCount == 3 }.onSaveAsCollection.shouldBeNull()
                server.session.writePermissions(setOf(Permission.ManageCollection))
                models.awaitModel<LibraryScreenModel.Loaded> { it.onSaveAsCollection != null }.onSaveAsCollection!!("Best in 4K")
                models.awaitModel<LibraryScreenModel.Loaded> { it.message == "Best in 4K was added to your collections." }
            }
            val sent = server.requests.single { it.method == HttpMethod.Post }.body as TextContent
            json.decodeFromString<CollectionBody>(sent.text) shouldBe CollectionBody(
                name = "Best in 4K",
                filter = CollectionFilter(
                    LibraryId("movies"),
                    LibraryQuery(minRating = 80, resolution = VideoResolution.UHD, addedWithin = 30),
                ),
            )
            val request = server.requests
                .last { it.url.encodedPath == PATH }
                .url.parameters
            listOf("minRating", "resolution", "addedWithin").map { request[it] } shouldBe listOf("80", "UHD", "30")
        }
    })
