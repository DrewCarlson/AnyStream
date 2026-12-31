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
package anystream.routes

import anystream.data.CollectionQueries
import anystream.data.DiscoveryQueries
import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.data.UserSession
import anystream.data.WatchingQueries
import anystream.db.AudiobookDao
import anystream.db.BookDao
import anystream.db.CollectionDao
import anystream.db.HomeLayoutDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.MusicListenDao
import anystream.db.PlaybackStatesDao
import anystream.db.PlaylistDao
import anystream.db.SearchableContentDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.TitleLogoDao
import anystream.db.UserAccessDao
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.json
import anystream.library.LibraryReader
import anystream.metadata.core.MetadataImageStore
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.TagType
import anystream.models.UserId
import anystream.models.UserMediaState
import anystream.models.api.CurrentlyWatching
import anystream.models.api.EpisodeResponse
import anystream.models.api.HomeResponse
import anystream.models.api.MovieResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.PlaylistItem
import anystream.models.api.SearchResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.TvShowsResponse
import anystream.service.DiscoveryService
import anystream.service.PinnedRows
import anystream.service.acquisition.TitleAcquisitions
import anystream.service.search.SearchService
import anystream.service.stream.StreamService
import anystream.service.stream.WatchedStateService
import anystream.util.CHANGES
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.nio.file.FileSystems
import kotlin.time.Duration.Companion.minutes

class WatchedRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })

        fun id(value: String) = MetadataId(value)

        fun watchedTest(block: suspend ApplicationTestBuilder.() -> Unit) =
            testApplication {
                val metadataDao = MetadataDao(db)
                val mediaLinkDao = MediaLinkDao(db)
                val playbackStatesDao = PlaybackStatesDao(db)
                val watchedMediaDao = WatchedMediaDao(db)
                val states = UserMediaStateQueries(db, metadataDao, playbackStatesDao, watchedMediaDao)
                val queries = MetadataDbQueries(db, metadataDao, TagsDao(db), mediaLinkDao, playbackStatesDao, watchedMediaDao, states)
                val streamService = StreamService(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
                val reader = LibraryReader(mediaLinkDao, LibraryDao(db), FileSystems.getDefault())
                val access = UserAccessDao(db)
                val collections = CollectionQueries(CollectionDao(db), metadataDao, PlaylistDao(db), queries, states)
                val musicDao = MusicDao(db, metadataDao, TagsDao(db), mediaLinkDao)
                val audiobookDao = AudiobookDao(db, TagsDao(db), mediaLinkDao)
                val bookDao = BookDao(db, metadataDao, TagsDao(db), mediaLinkDao)
                val homeLayoutDao = HomeLayoutDao(db)
                val controllers = listOf(
                    HomeRoutes(
                        queries,
                        WatchingQueries(db, metadataDao, mediaLinkDao, playbackStatesDao),
                        states,
                        access,
                        musicDao,
                        homeLayoutDao,
                        DiscoveryService(DiscoveryQueries(db), queries, CoroutineScope(Dispatchers.Default)),
                        reader,
                        metadataDao,
                        audiobookDao,
                        bookDao,
                        PinnedRows(homeLayoutDao, collections, PlaylistDao(db), metadataDao, queries, reader),
                        MetadataImageStore(FileSystems.getDefault().getPath("unused"), db),
                        TitleLogoDao(db),
                        MusicListenDao(db, musicDao),
                    ),
                    MediaRoutes(
                        queries,
                        metadataDao,
                        MediaLinkDao(db),
                        mockk(),
                        WatchedStateService(streamService, states, watchedMediaDao, bookDao, audiobookDao),
                        access,
                        TitleAcquisitions(
                            mockk { coEvery { findForTitles(any(), any(), any()) } returns emptyMap() },
                            mockk { coEvery { find(any(), any()) } returns null },
                            mockk(),
                        ),
                        mockk { coEvery { find(any(), any(), any(), any()) } returns null },
                    ),
                    LibraryRoutes(reader, mockk(), queries, mockk(), access, mockk()),
                    SearchRoutes(
                        SearchService(
                            SearchableContentDao(db),
                            metadataDao,
                            mediaLinkDao,
                            states,
                            collections,
                            musicDao,
                            audiobookDao,
                            bookDao,
                        ),
                        access,
                    ),
                )
                application {
                    install(ContentNegotiation) { json(json) }
                    install(Authentication) {
                        listOf(null, CHANGES).forEach { name ->
                            bearer(name) {
                                authenticate {
                                    val permissions = if (it.token == "guest") emptySet() else setOf(Permission.ViewCollection)
                                    UserSession(UserId(it.token), permissions)
                                }
                            }
                        }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    routing { controllers.forEach { it.init(this) } }
                }
                block()
            }

        suspend fun ApplicationTestBuilder.send(
            method: HttpMethod,
            path: String,
            user: String = "user",
        ) = client
            .request(path) {
                this.method = method
                bearerAuth(user)
            }.status

        suspend fun ApplicationTestBuilder.read(
            path: String,
            user: String = "user",
        ): String {
            val response = client.get(path) { bearerAuth(user) }
            response.status shouldBe HttpStatusCode.OK
            return response.bodyAsText()
        }

        test("users mark titles for themselves") {
            watchedTest {
                listOf("user", "other").forEach { library.addUser(it) }
                library.addMovie("movie")

                suspend fun state(user: String) =
                    json.decodeFromString<MovieResponse>(read("/media/movie", user)).userStates.getValue(id("movie"))

                client.request("/media/movie/watched") { method = HttpMethod.Put }.status shouldBe HttpStatusCode.Unauthorized
                send(HttpMethod.Put, "/media/movie/watched", "guest") shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Put, "/media/unknown/watched") shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Delete, "/media/unknown/watched") shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Delete, "/media/unknown/progress") shouldBe HttpStatusCode.NotFound

                send(HttpMethod.Put, "/media/movie/watched") shouldBe HttpStatusCode.NoContent
                state("user").isWatched shouldBe true
                state("other") shouldBe UserMediaState()
                send(HttpMethod.Delete, "/media/movie/watched", "other") shouldBe HttpStatusCode.NoContent
                state("user").isWatched shouldBe true
                send(HttpMethod.Delete, "/media/movie/watched") shouldBe HttpStatusCode.NoContent
                state("user") shouldBe UserMediaState()

                library.addPosition(UserId("user"), id("movie"))
                state("user").progress shouldBe 0.5f
                send(HttpMethod.Delete, "/media/movie/progress") shouldBe HttpStatusCode.NoContent
                state("user") shouldBe UserMediaState()
            }
        }

        test("every title in a response has a state") {
            watchedTest {
                library.addUser("user")
                library.addMovie("movie")
                library.addShow("show", mapOf(1 to 3))
                send(HttpMethod.Put, "/media/show-s1e1/watched") shouldBe HttpStatusCode.NoContent

                val show = json.decodeFromString<TvShowResponse>(read("/media/show"))
                show.upNext?.episode?.id shouldBe id("show-s1e2")
                show.userStates.mapValues { it.value.unwatchedCount } shouldBe
                    mapOf(id("show") to 2, id("show-s1") to 2, id("show-s1e2") to null)
                val season = json.decodeFromString<SeasonResponse>(read("/media/show-s1"))
                season.userStates.keys shouldBe setOf("show", "show-s1", "show-s1e1", "show-s1e2", "show-s1e3").map(::id).toSet()
                season.userStates
                    .getValue(id("show-s1e1"))
                    .watchedAt
                    .shouldNotBeNull()
                json.decodeFromString<EpisodeResponse>(read("/media/show-s1e2")).userStates.keys shouldBe
                    setOf("show", "show-s1e1", "show-s1e2", "show-s1e3").map(::id).toSet()

                json.decodeFromString<MoviesResponse>(read("/library/${library.libraryId(MediaKind.MOVIE).value}")).userStates shouldBe
                    mapOf(id("movie") to UserMediaState())
                json.decodeFromString<TvShowsResponse>(read("/library/${library.libraryId(MediaKind.TV).value}")).userStates shouldBe
                    mapOf(id("show") to UserMediaState(unwatchedCount = 2, isPartlyWatched = true))

                val search = json.decodeFromString<SearchResponse>(read("/search?query=show"))
                search.userStates.keys shouldBe
                    (search.tvShows.map { it.tvShow.id } + search.episodes.flatMap { listOf(it.episode.id, it.tvShow.id) }).toSet()
                search.userStates.getValue(id("show")).unwatchedCount shouldBe 2
            }
        }

        test("related titles have a state too, and titles their library") {
            watchedTest {
                library.addUser("user")
                listOf("movie", "similar").forEach { library.addMovie(it) }
                listOf("show", "alike").forEach { library.addShow(it, mapOf(1 to 2)) }
                val tagsDao = TagsDao(db)
                repeat(2) { index ->
                    val genre = tagsDao.insertTag("Genre $index", TagType.GENRE, null)
                    listOf("movie", "similar", "show", "alike").forEach { tagsDao.insertMetadataGenreLink(id(it), genre) }
                }
                send(HttpMethod.Put, "/media/similar/watched") shouldBe HttpStatusCode.NoContent

                val movie = json.decodeFromString<MovieResponse>(read("/media/movie"))
                movie.extras.related.movies
                    .map { it.id } shouldBe listOf(id("similar"))
                movie.userStates.mapValues { it.value.isWatched } shouldBe mapOf(id("similar") to true, id("movie") to false)
                movie.libraryId shouldBe library.libraryId(MediaKind.MOVIE)

                val show = json.decodeFromString<TvShowResponse>(read("/media/show"))
                show.extras.related.tvShows
                    .map { it.id } shouldBe listOf(id("alike"))
                show.userStates.getValue(id("alike")).unwatchedCount shouldBe 2
                show.libraryId shouldBe library.libraryId(MediaKind.TV)
            }
        }

        test("an unknown title is not found") {
            watchedTest {
                send(HttpMethod.Get, "/media/unknown") shouldBe HttpStatusCode.NotFound
            }
        }

        test("the home screen lists what to continue with until it is removed") {
            watchedTest {
                listOf("user", "other").forEach { library.addUser(it) }
                library.addMovie("movie")
                listOf("open", "next").forEach { library.addShow(it, mapOf(1 to 2)) }
                library.addPosition(UserId("user"), id("open-s1e1"))
                library.addPosition(UserId("user"), id("movie"))
                send(HttpMethod.Put, "/media/next-s1e1/watched") shouldBe HttpStatusCode.NoContent

                suspend fun home(user: String = "user") = json.decodeFromString<HomeResponse>(read("/home", user))

                val home = home()
                home.nextUp.map { it.upNext.episode.id } shouldBe listOf(id("next-s1e2"))
                home.userStates.keys shouldBe
                    setOf("movie", "open", "open-s1", "open-s1e1", "next", "next-s1e2").map(::id).toSet()
                home.userStates.getValue(id("open-s1e1")).progress shouldBe 0.5f
                json.decodeFromString<CurrentlyWatching>(read("/home/watching")) shouldBe home.currentlyWatching
                home("other").run {
                    nextUp.shouldBeEmpty()
                    currentlyWatching.playbackStates.shouldBeEmpty()
                }

                listOf("open", "next", "movie").forEach {
                    send(HttpMethod.Delete, "/media/$it/progress") shouldBe HttpStatusCode.NoContent
                }
                home().run {
                    nextUp.shouldBeEmpty()
                    currentlyWatching.playbackStates.shouldBeEmpty()
                    userStates.getValue(id("next")).unwatchedCount shouldBe 1
                }
                send(HttpMethod.Put, "/media/open-s1e1/watched") shouldBe HttpStatusCode.NoContent
                home().nextUp.map { it.upNext.episode.id } shouldBe listOf(id("open-s1e2"))
            }
        }

        test("either mark takes what was started off the home screen") {
            watchedTest {
                val user = library.addUser("user")
                library.addMovie("movie")
                library.addShow("show", mapOf(1 to 2))

                suspend fun home() = json.decodeFromString<HomeResponse>(read("/home"))

                listOf(HttpMethod.Put, HttpMethod.Delete).forEach { method ->
                    val isWatched = method == HttpMethod.Put
                    library.addPosition(user, id("movie"))
                    library.addPosition(user, id("show-s1e2"))
                    home().run {
                        currentlyWatching.playbackStates.size shouldBe 2
                        listOf("movie", "show").map { userStates.getValue(id(it)) }.forEach {
                            it.canMarkWatched shouldBe true
                            it.canMarkUnwatched shouldBe true
                        }
                    }
                    listOf("movie", "show").forEach { send(method, "/media/$it/watched") shouldBe HttpStatusCode.NoContent }
                    home().run {
                        currentlyWatching.playbackStates.shouldBeEmpty()
                        nextUp.shouldBeEmpty()
                        userStates.getValue(id("movie")) shouldBe
                            UserMediaState(watchedAt = userStates.getValue(id("movie")).watchedAt)
                        userStates.getValue(id("movie")).isWatched shouldBe isWatched
                        userStates.getValue(id("show")) shouldBe UserMediaState(unwatchedCount = if (isWatched) 0 else 2)
                    }
                }
            }
        }

        test("what was removed from the home screen can be brought back once") {
            watchedTest {
                listOf("user", "other").forEach { library.addUser(it) }
                library.addMovie("movie")
                listOf("open", "next").forEach { library.addShow(it, mapOf(1 to 2)) }
                listOf("movie", "open-s1e1").forEach { library.addPosition(UserId("user"), id(it)) }
                send(HttpMethod.Put, "/media/next-s1e1/watched") shouldBe HttpStatusCode.NoContent

                suspend fun home() =
                    json.decodeFromString<HomeResponse>(read("/home")).run {
                        currentlyWatching.playbackStates.map { it.metadataId }.toSet() to nextUp.map { it.upNext.episode.id }
                    }

                val before = home()
                before shouldBe (setOf(id("movie"), id("open-s1e1")) to listOf(id("next-s1e2")))
                val titles = listOf("movie", "open", "next")
                titles.forEach { send(HttpMethod.Put, "/media/$it/progress") shouldBe HttpStatusCode.NotFound }
                titles.forEach { send(HttpMethod.Delete, "/media/$it/progress") shouldBe HttpStatusCode.NoContent }
                home() shouldBe (emptySet<MetadataId>() to emptyList<MetadataId>())

                titles.forEach { send(HttpMethod.Put, "/media/$it/progress", "other") shouldBe HttpStatusCode.NotFound }
                titles.forEach { send(HttpMethod.Put, "/media/$it/progress") shouldBe HttpStatusCode.NoContent }
                home() shouldBe before
                send(HttpMethod.Put, "/media/movie/progress") shouldBe HttpStatusCode.NotFound
            }
        }

        test("a new position isn't replaced by the one that was removed") {
            watchedTest {
                val user = library.addUser("user")
                val movie = library.addMovie("movie")
                library.addPosition(user, movie)
                send(HttpMethod.Delete, "/media/movie/progress") shouldBe HttpStatusCode.NoContent
                library.addPosition(user, movie, 10.minutes)
                send(HttpMethod.Put, "/media/movie/progress") shouldBe HttpStatusCode.NoContent
                PlaybackStatesDao(db).all().map { it.position } shouldBe listOf(10.minutes)
            }
        }

        test("all episodes before one are marked, but no specials") {
            watchedTest {
                val user = library.addUser("user")
                library.addMovie("movie")
                library.addShow("show", mapOf(0 to 2, 1 to 2, 2 to 3))
                val marks = WatchedMediaDao(db)

                suspend fun watched() =
                    listOf("s0e1", "s0e2", "s1e1", "s1e2", "s2e1", "s2e2", "s2e3")
                        .filter { marks.findWatchedAt(user, listOf(id("show-$it"))).isNotEmpty() }

                listOf("movie", "show", "show-s1", "unknown").forEach {
                    send(HttpMethod.Put, "/media/$it/previous/watched") shouldBe HttpStatusCode.NotFound
                }
                send(HttpMethod.Put, "/media/show-s1e1/previous/watched") shouldBe HttpStatusCode.NoContent
                watched().shouldBeEmpty()
                send(HttpMethod.Put, "/media/show-s2e2/previous/watched") shouldBe HttpStatusCode.NoContent
                watched() shouldBe listOf("s1e1", "s1e2", "s2e1")
                send(HttpMethod.Put, "/media/show-s0e2/previous/watched") shouldBe HttpStatusCode.NoContent
                watched() shouldBe listOf("s0e1", "s1e1", "s1e2", "s2e1")
            }
        }

        test("the episodes of a show are shuffled in an order that stays the same") {
            watchedTest {
                library.addUser("user")
                library.addMovie("movie")
                library.addShow("show", mapOf(0 to 1, 1 to 20), hasFile = { _, episode -> episode != 3 })

                suspend fun shuffle(seed: Int) =
                    json.decodeFromString<List<PlaylistItem>>(read("/media/show/shuffle?seed=$seed")).map { it.metadataId.value }

                send(HttpMethod.Get, "/media/movie/shuffle") shouldBe HttpStatusCode.NotFound
                val inOrder = (1..20).filter { it != 3 }.map { "show-s1e$it" }
                val shuffled = shuffle(seed = 1)
                shuffled shouldContainExactlyInAnyOrder inOrder
                shuffled shouldNotBe inOrder
                shuffle(seed = 1) shouldBe shuffled
                shuffle(seed = 2) shouldNotBe shuffled
            }
        }
    })
