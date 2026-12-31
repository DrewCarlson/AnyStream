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
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.TvShow
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookProgress
import anystream.models.api.Book
import anystream.models.api.CurrentlyWatching
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.MusicAlbum
import anystream.models.api.NextUp
import anystream.models.api.Popular
import anystream.models.api.ReadingProgress
import anystream.models.api.RecentlyAdded
import anystream.models.api.UpNext
import anystream.models.api.WatchlistItem
import anystream.presentation.home.HomeItem
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.home.HomeSection
import anystream.presentation.home.move
import anystream.presentation.home.toFeatured
import anystream.presentation.home.toSections
import anystream.presentation.home.without
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardAction.RemoveFromWatching
import anystream.presentation.media.MediaCardAction.SetInWatchlist
import anystream.presentation.media.MediaCardAction.SetWatched
import anystream.presentation.media.MediaCardAction.StartOver
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.WatchedChanges
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val current = episode(1, 2)
private val next = episode(2, 1)
private val currentShow = show("current")
private val nextShow = show("next")
private val states = mapOf(
    currentShow.id to UserMediaState(unwatchedCount = 3),
    current.id to UserMediaState(progress = 0.25f),
    nextShow.id to UserMediaState(unwatchedCount = 1),
    next.id to UserMediaState(),
)

private fun home(
    isWatching: Boolean = true,
    userStates: Map<MetadataId, UserMediaState> = states,
    watchlist: List<WatchlistItem> = emptyList(),
    nextWatchedAt: Instant? = null,
    layout: List<HomeRow> = emptyList(),
    discovery: List<DiscoveryRow> = emptyList(),
    audiobooks: List<Audiobook> = emptyList(),
    logoIds: Set<MetadataId> = emptySet(),
    currentlyReading: List<Book> = emptyList(),
    playedAlbums: List<MusicAlbum> = emptyList(),
): HomeResponse {
    val state = watched(current, position = 10.minutes)
    return HomeResponse(
        currentlyWatching = CurrentlyWatching(
            playbackStates = listOf(state).filter { isWatching },
            movies = emptyMap(),
            tvShows = mapOf(state.id to (current to currentShow)),
            tvSeasons = emptyList(),
        ),
        recentlyAdded = RecentlyAdded(emptyMap(), listOf(currentShow, nextShow)),
        popular = Popular(emptyMap(), emptyList()),
        nextUp = listOf(NextUp(nextShow, UpNext(next, link(next).id), nextWatchedAt)),
        userStates = userStates,
        watchlist = watchlist,
        layout = layout,
        discovery = discovery,
        audiobooks = audiobooks,
        logoIds = logoIds,
        currentlyReading = currentlyReading,
        playedAlbums = playedAlbums,
    )
}

private val usualRows = HomeRowType.entries.map { HomeRow(it.id, it.title) }

private fun because(title: String) =
    listOf(
        DiscoveryRow(HomeRowType.BECAUSE_YOU_WATCHED.id, "Because you watched $title", listOf(WatchlistItem(tvShow = show("new")))),
    )

private fun FakeServer.answerHome(response: HomeResponse) {
    bodies["/api/home"] = { json.encodeToString(response) }
}

private fun HomeScreenModel.Loaded.cards(section: String) = sections.firstOrNull { it.title == section }?.cards.orEmpty()

class HomeScreenPresenterTest :
    FunSpec({
        test("what was started and what comes next can be played and changed") {
            val server = FakeServer().apply { answerHome(home()) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.sections.map { it.title } shouldContainExactly listOf("Continue watching", "Recently added shows")

                val (started, upNext) = loaded.cards("Continue watching")
                started.title shouldBe "current"
                started.subtitle shouldBe "S1 E2 · Episode 2"
                started.mediaLinkId shouldBe link(current).id
                started.state?.progress shouldBe 0.25f
                started.remaining shouldBe 30.minutes
                started.actions shouldContainExactly listOf(
                    MediaCardAction.Play(link(current).id, "Resume"),
                    StartOver(current.id, link(current).id, isWatched = false),
                    MediaCardAction.Open(currentShow.id, "Go to show"),
                    MediaCardAction.Open(current.id, "Go to episode"),
                    SetWatched(current.id, true),
                    SetWatched(current.id, false),
                    RemoveFromWatching(currentShow.id, "Remove from Continue watching"),
                )
                upNext.mediaLinkId shouldBe link(next).id
                upNext.shortFacts shouldBe upNext.subtitle
                upNext.actions.last() shouldBe RemoveFromWatching(nextShow.id, "Remove from Continue watching")
                upNext.actions.filterIsInstance<SetWatched>() shouldContainExactly listOf(SetWatched(next.id, true))
                loaded.cards("Recently added shows").map { it.state?.unwatchedCount } shouldContainExactly listOf(3, 1)
            }
        }

        test("the newest of what is continued is featured, unless its row is hidden") {
            val hidden = HomeRow(HomeRowType.CONTINUE_WATCHING.id, isHidden = true)

            suspend fun featured(response: HomeResponse): MediaCardModel? {
                val server = FakeServer().apply { answerHome(response) }
                val presenter = HomeScreenPresenter(server.client())
                val props = HomeScreenProps(server.changes())
                var card: MediaCardModel? = null
                present({ presenter.model(props) }) { models -> card = models.awaitModel<HomeScreenModel.Loaded>().featured }
                return card
            }
            featured(home()).shouldNotBeNull().run {
                metadataId shouldBe current.id
                titleId shouldBe currentShow.id
                play?.label shouldBe "Resume"
                facts shouldContainExactly listOf("S1 E2 · Episode 2", "30 min left")
                shortFacts shouldBe "S1 E2 · 30 min left"
            }
            featured(home(layout = listOf(hidden))).shouldBeNull()
        }

        test("the last added title with a backdrop is featured when nothing is continued") {
            val added = Instant.fromEpochSeconds(0)
            val movie = Movie(
                id = MetadataId("movie"),
                title = "Movie",
                overview = "",
                tmdbId = 1,
                imdbId = null,
                runtime = 90.minutes,
                releaseDate = Instant.parse("2008-05-01T00:00:00Z"),
                createdAt = added + 1.minutes,
                contentRating = "PG",
            )
            val started = Audiobook(
                id = MetadataId("book"),
                title = "Book",
                duration = 60.minutes,
                addedAt = added,
                progress = AudiobookProgress(15.minutes, added),
            )

            fun featured(withBackdrop: Set<MetadataId>): MediaCardModel? {
                val home = HomeResponse(
                    currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
                    recentlyAdded = RecentlyAdded(mapOf(movie to null), listOf(currentShow)),
                    popular = Popular(emptyMap(), emptyList()),
                    audiobooks = listOf(started),
                    backdropIds = withBackdrop,
                    logoIds = setOf(movie.id),
                )
                return home.toFeatured(home.toSections(emptyList(), emptyMap()), emptyMap())
            }
            featured(emptySet()).shouldBeNull()
            featured(setOf(currentShow.id)).shouldNotBeNull().run {
                metadataId shouldBe currentShow.id
                hasLogo shouldBe false
            }
            featured(setOf(currentShow.id, movie.id)).shouldNotBeNull().run {
                metadataId shouldBe movie.id
                hasLogo shouldBe true
                play.shouldBeNull()
                facts shouldContainExactly listOf("2008 · 1 hr 30 min · PG")
            }
        }

        test("what was watched last comes first, whether it was finished or not") {
            suspend fun order(nextWatchedAt: Instant?): List<MetadataId> {
                val server = FakeServer().apply { answerHome(home(nextWatchedAt = nextWatchedAt)) }
                val presenter = HomeScreenPresenter(server.client())
                val props = HomeScreenProps(server.changes())
                var ids = emptyList<MetadataId>()
                present({ presenter.model(props) }) { models ->
                    ids = models.awaitModel<HomeScreenModel.Loaded>().cards("Continue watching").map { it.metadataId }
                }
                return ids
            }
            val startedAt = watched(current, position = 10.minutes).updatedAt
            order(startedAt + 1.minutes) shouldContainExactly listOf(next.id, current.id)
            order(startedAt - 1.minutes) shouldContainExactly listOf(current.id, next.id)
            // Older servers don't tell.
            order(null) shouldContainExactly listOf(current.id, next.id)
        }

        test("music and everything to read have rows of their own") {
            fun time(minutes: Int) = Instant.fromEpochSeconds(0) + minutes.minutes

            val audiobooks = listOf(4, 2).map { minutes ->
                val progress = AudiobookProgress(15.minutes, time(minutes))
                Audiobook(MetadataId("listen $minutes"), "Listen", duration = 60.minutes, addedAt = time(0), progress = progress)
            }
            val books = listOf(
                Book(MetadataId("next 5"), "Next", nextSince = time(5)),
                Book(MetadataId("read 3"), "Read", progress = ReadingProgress(position = 1, updatedAt = time(3))),
                Book(MetadataId("older server"), "Older server"),
            )
            val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")
            val server = FakeServer().apply {
                answerHome(home(layout = usualRows, audiobooks = audiobooks, currentlyReading = books, playedAlbums = listOf(album)))
            }
            val presenter = HomeScreenPresenter(server.client())
            present({ presenter.model(HomeScreenProps(server.changes())) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.cards("Continue watching").map { it.metadataId } shouldContainExactly listOf(current.id, next.id)
                loaded.sections.map { it.title }.take(3) shouldContainExactly
                    listOf("Continue watching", "Continue listening", "Continue reading")
                loaded.sections[1].items shouldContainExactly listOf(HomeItem.Album(album))
                loaded.sections[2].items.map { it.id.value } shouldContainExactly
                    listOf("next 5", "listen 4", "read 3", "listen 2", "older server")
                loaded.cards("Continue reading").first().run {
                    isAudiobook shouldBe true
                    state?.progress shouldBe 0.25f
                }
            }
        }

        test("episodes have the logo of their show, also after a change") {
            val server = FakeServer().apply { answerHome(home(logoIds = setOf(currentShow.id))) }
            val presenter = HomeScreenPresenter(server.client())
            present({ presenter.model(HomeScreenProps(server.changes())) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.cards("Continue watching").associate { it.metadataId to it.hasLogo } shouldBe
                    mapOf(current.id to true, next.id to false)
                loaded.featured?.hasLogo shouldBe true
            }
            home(logoIds = setOf(currentShow.id)).without(setOf(next.id), emptySet()).logoIds shouldBe setOf(currentShow.id)
        }

        test("removing a title from the watchlist changes nothing else") {
            val watchlist = listOf(currentShow, nextShow).map { WatchlistItem(tvShow = it) }
            val server = FakeServer().apply { answerHome(home(watchlist = watchlist)) }
            val saved = CompletableDeferred<String>()
            server.bodies["/api/watchlist/current"] = { saved.await() }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.sections.map { it.title } shouldContainExactly
                    listOf("Continue watching", "Recently added shows", "Watchlist")
                val remove = SetInWatchlist(currentShow.id, false)
                val card = loaded.cards("Watchlist").first()
                card.actions shouldContainExactly listOf(SetWatched(currentShow.id, true), remove)

                loaded.onChange(remove)
                val removed = models.awaitModel<HomeScreenModel.Loaded> { it.cards("Watchlist").size == 1 }
                (removed.sections - loaded.sections.toSet()).map { it.title } shouldContainExactly listOf("Watchlist")
                removed.userStates shouldBe loaded.userStates

                server.answerHome(home(watchlist = watchlist.reversed()))
                saved.complete("")
                // It may have been added again on another device.
                models.awaitModel<HomeScreenModel.Loaded> { it.watchlist == watchlist.reversed() }
            }
            server.requests.first { it.url.encodedPath == "/api/watchlist/current" }.method shouldBe HttpMethod.Delete
        }

        test("nothing can be changed on an older server") {
            val server = FakeServer().apply { answerHome(home(userStates = emptyMap())) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded
                    .cards("Continue watching")
                    .first()
                    .state
                    ?.progress shouldBe 0.25f
                loaded.sections
                    .flatMap { it.cards }
                    .flatMap { it.actions }
                    .filterIsInstance<MediaCardAction.Change>()
                    .shouldBeEmpty()
            }
        }

        test("a change is shown at once and stays until it was loaded again") {
            val server = FakeServer().apply { answerHome(home()) }
            val saved = CompletableDeferred<String>()
            val reloaded = CompletableDeferred<String>()
            server.bodies["/api/media/${current.id.value}/watched"] = { saved.await() }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<HomeScreenModel.Loaded>().onChange(SetWatched(current.id, true))
                models
                    .awaitModel<HomeScreenModel.Loaded> { it.cards("Continue watching").none { card -> card.metadataId == current.id } }
                    .userStates[current.id]
                    ?.isWatched shouldBe true

                server.bodies["/api/home"] = { reloaded.await() }
                saved.complete("")
                val watched = states + mapOf(
                    current.id to UserMediaState(watchedAt = Instant.fromEpochSeconds(1)),
                    currentShow.id to UserMediaState(unwatchedCount = 2),
                )
                reloaded.complete(json.encodeToString(home(isWatching = false, userStates = watched)))
                models
                    .awaitModel<HomeScreenModel.Loaded> { it.userStates == watched }
                    .cards("Continue watching")
                    .map { it.metadataId } shouldContainExactly listOf(next.id)
            }
        }

        test("a change that fails is undone with a message") {
            val server = FakeServer().apply { answerHome(home()) }
            val answer = CompletableDeferred<String>()
            server.bodies["/api/media/next/progress"] = {
                answer.await()
                error("offline")
            }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.onChange(RemoveFromWatching(nextShow.id, ""))
                models.awaitModel<HomeScreenModel.Loaded> { it.cards("Continue watching").size == 1 }
                answer.complete("")
                val undone = models.awaitModel<HomeScreenModel.Loaded> { it.message != null }
                undone.sections shouldBe loaded.sections
                undone.onMessageShown()
                models.awaitModel<HomeScreenModel.Loaded> { it.message == null }
            }
        }

        test("what was removed can be brought back") {
            val server = FakeServer().apply { answerHome(home()) }
            server.bodies["/api/media/next/progress"] = { "" }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.onUndo.shouldBeNull()
                loaded.onChange(RemoveFromWatching(nextShow.id, ""))
                val removed = models.awaitModel<HomeScreenModel.Loaded> { it.onUndo != null }
                removed.message shouldBe "Removed from Continue watching."
                removed.onUndo.shouldNotBeNull()()
                models.awaitModel<HomeScreenModel.Loaded> { it.message == null && it.cards("Continue watching").size == 2 }
            }
            server.requests.filter { it.url.encodedPath == "/api/media/next/progress" }.map { it.method } shouldContainExactly
                listOf(HttpMethod.Delete, HttpMethod.Put)
        }

        test("starting over forgets the position before it plays") {
            val server = FakeServer().apply { answerHome(home()) }
            val path = "/api/media/${current.id.value}/watched"
            val played = mutableListOf<MediaLinkId>()
            val changes = WatchedChanges(server.client(), CoroutineScope(Dispatchers.Unconfined), onPlay = { played += it })
            val action = StartOver(current.id, link(current).id, isWatched = false)

            changes.submit(action)
            played.shouldBeEmpty()
            changes.message shouldBe "Couldn't start over."
            server.bodies[path] = { "" }
            changes.submit(action)
            played shouldContainExactly listOf(link(current).id)
            server.requests.last { it.url.encodedPath == path }.method shouldBe HttpMethod.Delete
        }

        test("the rows are in the order of the user, without hidden ones") {
            val rows = usualRows
                .move(
                    index = HomeRowType.BECAUSE_YOU_WATCHED.ordinal,
                    step = HomeRowType.WATCHLIST.ordinal - HomeRowType.BECAUSE_YOU_WATCHED.ordinal,
                ).map { if (it.id == HomeRowType.CONTINUE_WATCHING.id) it.copy(isHidden = true) else it }
            val server = FakeServer().apply { answerHome(home(layout = usualRows, discovery = because("a"))) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                // Until something is changed there are only a few.
                loaded.sections.map { it.title } shouldContainExactly listOf("Continue watching", "Recently added shows")

                server.answerHome(home(layout = rows, discovery = because("b")))
                loaded.onRefresh()
                val changed = models.awaitModel<HomeScreenModel.Loaded> { it.rows == rows }
                changed.sections.map { it.title } shouldContainExactly listOf("Because you watched b", "Recently added shows")
            }
        }

        test("rows that were added are shown in their place") {
            val rows = usualRows.take(1) + listOf(HomeRow("collection:a", "Kids"), HomeRow("library:movies", "New")) + usualRows.drop(1)
            val added = rows.slice(1..2).map { DiscoveryRow(it.id, it.title, listOf(WatchlistItem(tvShow = show(it.title)))) }
            val server = FakeServer().apply { answerHome(home(layout = rows, discovery = because("a") + added)) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.sections.map { it.title } shouldContainExactly
                    listOf("Continue watching", "Kids", "New", "Recently added shows", "Because you watched a")
                loaded.sections.map { it.library?.id?.value } shouldContainExactly listOf(null, null, "movies", null, null)
            }
        }

        test("a home screen without content can be changed when rows are hidden") {
            val empty = HomeResponse(
                currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
                recentlyAdded = RecentlyAdded(emptyMap(), emptyList()),
                popular = Popular(emptyMap(), emptyList()),
                layout = usualRows.map { it.copy(isHidden = true) },
            )
            val server = FakeServer().apply { answerHome(empty) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.sections.shouldBeEmpty()
                loaded.rows.size shouldBe usualRows.size
            }
        }

        test("every kind of new titles has a row of its own, the newest first") {
            fun shows(vararg ages: Pair<String, Int>) =
                ages.map { (id, age) ->
                    TvShow(
                        id = MetadataId(id),
                        name = id,
                        tmdbId = 1,
                        overview = "",
                        firstAirDate = null,
                        createdAt = Instant.fromEpochSeconds(1_000L - age),
                    )
                }
            val albums = listOf("album 1", "album 2").map { MusicAlbum(MetadataId(it), it, MetadataId("artist"), "Artist") }
            val addedAt = Instant.fromEpochSeconds(1)
            val audiobooks = listOf(
                Audiobook(
                    MetadataId("heard"),
                    "heard",
                    addedAt = addedAt,
                    progress = AudiobookProgress(1.minutes, addedAt, isFinished = true),
                ),
            )
            val libraries = listOf(
                Library(LibraryId("tv"), MediaKind.TV, "Shows"),
                Library(LibraryId("more-tv"), MediaKind.TV, "More shows"),
                Library(LibraryId("music"), MediaKind.MUSIC, "Music"),
            )

            fun sections(layout: List<HomeRow>): List<HomeSection> =
                HomeResponse(
                    currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
                    recentlyAdded = RecentlyAdded(emptyMap(), shows("old" to 30, "new" to 10, "older" to 40)),
                    popular = Popular(emptyMap(), emptyList()),
                    recentAlbums = albums,
                    recentBooks = listOf(Book(MetadataId("book"), "book")),
                    layout = layout,
                    recentAudiobooks = audiobooks,
                ).toSections(libraries, emptyMap())

            val sections = sections(usualRows)
            sections.map { it.title } shouldContainExactly
                listOf("shows", "music", "audiobooks", "books").map { "Recently added $it" }
            sections.map { section -> section.items.map { it.id.value } } shouldContainExactly
                listOf(listOf("new", "old", "older"), listOf("album 1", "album 2"), listOf("heard"), listOf("book"))
            sections.map { it.library?.id?.value } shouldContainExactly listOf(null, "music", null, null)
            sections[2].cards.single().run {
                state?.isWatched shouldBe true
                remaining.shouldBeNull()
            }
            // Older servers have no rows.
            sections(emptyList()).map { it.title } shouldContainExactly sections.map { it.title }

            val changed = usualRows
                .map { it.copy(isHidden = it.id == HomeRowType.RECENTLY_ADDED_MUSIC.id) }
                .move(HomeRowType.RECENTLY_ADDED_AUDIOBOOKS.ordinal, -1)
                .move(HomeRowType.RECENTLY_ADDED_MUSIC.ordinal, -1)
            sections(changed).map { it.title } shouldContainExactly
                listOf("audiobooks", "shows", "books").map { "Recently added $it" }
        }

        test("an older server has no rows to change") {
            val server = FakeServer().apply { answerHome(home()) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<HomeScreenModel.Loaded>().rows.shouldBeEmpty()
            }
        }

        test("a row only moves inside of the list") {
            val rows = listOf("a", "b", "c").map { HomeRow(it) }
            rows.move(1, -1).map { it.id } shouldContainExactly listOf("b", "a", "c")
            rows.move(1, 1).map { it.id } shouldContainExactly listOf("a", "c", "b")
            rows.move(0, -1) shouldBe rows
            rows.move(2, 1) shouldBe rows
        }

        test("a change while it loads doesn't start over") {
            val answer = CompletableDeferred<String>()
            val server = FakeServer()
            server.bodies["/api/home"] = { answer.await() }
            val client = server.client()
            val changes = server.changes(client)

            fun loads() = server.requests.count { it.url.encodedPath == "/api/home" }
            present({ HomeScreenPresenter(client).model(HomeScreenProps(changes)) }) { models ->
                models.awaitModel<HomeScreenModel.Loading>()
                eventually(5.seconds) { loads() shouldBe 1 }
                changes.reload()
                changes.reload()
                delay(100)
                loads() shouldBe 1
                answer.complete(json.encodeToString(home()))
                models.awaitModel<HomeScreenModel.Loaded>()
                eventually(5.seconds) { loads() shouldBe 2 }
            }
        }

        test("a failed refresh keeps the content") {
            val server = FakeServer().apply { answerHome(home()) }
            val answer = CompletableDeferred<Unit>()
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                server.bodies["/api/home"] = {
                    answer.await()
                    error("offline")
                }
                loaded.onRefresh()
                models.awaitModel<HomeScreenModel.Loaded> { it.isRefreshing }
                answer.complete(Unit)
                models
                    .awaitModel<HomeScreenModel.Loaded> { !it.isRefreshing && it.message != null }
                    .sections shouldBe loaded.sections
            }
        }
    })
