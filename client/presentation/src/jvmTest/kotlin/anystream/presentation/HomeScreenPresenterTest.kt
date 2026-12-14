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
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookProgress
import anystream.models.api.CurrentlyWatching
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeLayout
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.NextUp
import anystream.models.api.Popular
import anystream.models.api.RandomTitle
import anystream.models.api.RecentlyAdded
import anystream.models.api.UpNext
import anystream.models.api.WatchlistItem
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.home.move
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardAction.RemoveFromWatching
import anystream.presentation.media.MediaCardAction.SetInWatchlist
import anystream.presentation.media.MediaCardAction.SetWatched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Duration.Companion.minutes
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
    )
}

private val usualRows = HomeRowType.entries.map { HomeRow(it.id, it.title) }

private fun because(title: String) =
    listOf(
        DiscoveryRow(HomeRowType.BECAUSE_YOU_WATCHED.id, "Because You Watched $title", listOf(WatchlistItem(tvShow = show("new")))),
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
                loaded.sections.map { it.title } shouldContainExactly listOf("Continue Watching", "Recently Added TV")

                val (started, upNext) = loaded.cards("Continue Watching")
                started.title shouldBe "current"
                started.subtitle shouldBe "S1 E2 · Episode 2"
                started.mediaLinkId shouldBe link(current).id
                started.state?.progress shouldBe 0.25f
                started.remaining shouldBe 30.minutes
                started.actions shouldContainExactly listOf(
                    MediaCardAction.Play(link(current).id, "Resume"),
                    MediaCardAction.Open(currentShow.id, "Go to show"),
                    MediaCardAction.Open(current.id, "Go to episode"),
                    SetWatched(current.id, true),
                    RemoveFromWatching(currentShow.id, "Remove from Continue Watching"),
                )
                upNext.mediaLinkId shouldBe link(next).id
                upNext.actions.last() shouldBe RemoveFromWatching(nextShow.id, "Remove from Continue Watching")
                loaded.cards("Recently Added TV").map { it.state?.unwatchedCount } shouldContainExactly listOf(3, 1)
            }
        }

        test("what was watched last comes first, whether it was finished or not") {
            suspend fun order(nextWatchedAt: Instant?): List<MetadataId> {
                val server = FakeServer().apply { answerHome(home(nextWatchedAt = nextWatchedAt)) }
                val presenter = HomeScreenPresenter(server.client())
                val props = HomeScreenProps(server.changes())
                var ids = emptyList<MetadataId>()
                present({ presenter.model(props) }) { models ->
                    ids = models.awaitModel<HomeScreenModel.Loaded>().cards("Continue Watching").map { it.metadataId }
                }
                return ids
            }
            val startedAt = watched(current, position = 10.minutes).updatedAt
            order(startedAt + 1.minutes) shouldContainExactly listOf(next.id, current.id)
            order(startedAt - 1.minutes) shouldContainExactly listOf(current.id, next.id)
            // Older servers don't tell.
            order(null) shouldContainExactly listOf(current.id, next.id)
        }

        test("books are continued in the same list") {
            val startedAt = watched(current, position = 10.minutes).updatedAt
            val books = listOf(1, -1).map { offset ->
                val progress = AudiobookProgress(15.minutes, startedAt + offset.minutes)
                Audiobook(MetadataId("book$offset"), "Book", duration = 60.minutes, addedAt = startedAt, progress = progress)
            }
            val server = FakeServer().apply { answerHome(home(audiobooks = books)) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val cards = models.awaitModel<HomeScreenModel.Loaded>().cards("Continue Watching")
                cards.map { it.metadataId.value } shouldContainExactly listOf("book1", current.id.value, "book-1", next.id.value)
                cards.first().isAudiobook shouldBe true
                cards.first().state?.progress shouldBe 0.25f
            }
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
                    listOf("Continue Watching", "Watchlist", "Recently Added TV")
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
                    .cards("Continue Watching")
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
                    .awaitModel<HomeScreenModel.Loaded> { it.cards("Continue Watching").none { card -> card.metadataId == current.id } }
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
                    .cards("Continue Watching")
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
                models.awaitModel<HomeScreenModel.Loaded> { it.cards("Continue Watching").size == 1 }
                answer.complete("")
                val undone = models.awaitModel<HomeScreenModel.Loaded> { it.message != null }
                undone.sections shouldBe loaded.sections
                undone.onMessageShown()
                models.awaitModel<HomeScreenModel.Loaded> { it.message == null }
            }
        }

        test("the rows change at once and stay when they were saved") {
            val server = FakeServer().apply { answerHome(home(layout = usualRows, discovery = because("a"))) }
            val saved = CompletableDeferred<String>()
            server.bodies["/api/home/layout"] = { saved.await() }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.sections.map { it.title } shouldContainExactly
                    listOf("Continue Watching", "Recently Added TV", "Because You Watched a")

                // The rows between them are empty.
                val rows = usualRows
                    .move(
                        index = HomeRowType.BECAUSE_YOU_WATCHED.ordinal,
                        step = HomeRowType.RECENTLY_ADDED_TV.ordinal - HomeRowType.BECAUSE_YOU_WATCHED.ordinal,
                    ).map { if (it.id == HomeRowType.CONTINUE_WATCHING.id) it.copy(isHidden = true) else it }
                loaded.onRowsChange(rows)
                val changed = models.awaitModel<HomeScreenModel.Loaded> { it.rows == rows }
                changed.sections.map { it.title } shouldContainExactly listOf("Because You Watched a", "Recently Added TV")

                server.answerHome(home(layout = rows, discovery = because("b")))
                saved.complete("")
                val reloaded = models.awaitModel<HomeScreenModel.Loaded> { it.discovery == because("b") }
                reloaded.sections.map { it.title } shouldContainExactly listOf("Because You Watched b", "Recently Added TV")

                val body = server.requests.single { it.method == HttpMethod.Put }.body as TextContent
                json.decodeFromString<HomeLayout>(body.text).rows shouldBe rows
            }
        }

        test("rows that were added are shown in their place, and removed when they are missing") {
            val rows = usualRows.take(1) + listOf(HomeRow("collection:a", "Kids"), HomeRow("library:movies", "New")) + usualRows.drop(1)
            val added = rows.slice(1..2).map { DiscoveryRow(it.id, it.title, listOf(WatchlistItem(tvShow = show(it.title)))) }
            val server = FakeServer().apply { answerHome(home(layout = rows, discovery = because("a") + added)) }
            server.bodies["/api/home/rows/collection:a"] = { "" }
            server.bodies["/api/home/layout"] = { "" }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.sections.map { it.title } shouldContainExactly
                    listOf("Continue Watching", "Kids", "New", "Recently Added TV", "Because You Watched a")
                loaded.sections.map { it.library?.id?.value } shouldContainExactly listOf(null, null, "movies", null, null)

                val others = rows.filterNot { it.id == "collection:a" }
                server.answerHome(home(layout = others, discovery = because("b") + added.drop(1)))
                loaded.onRowsChange(others)
                models
                    .awaitModel<HomeScreenModel.Loaded> { it.discovery.first() == because("b").first() }
                    .sections
                    .map { it.title } shouldContainExactly listOf("Continue Watching", "New", "Recently Added TV", "Because You Watched b")
            }
            server.requests.filter { it.method != HttpMethod.Get }.map { "${it.method.value} ${it.url.encodedPath}" } shouldContainExactly
                listOf("DELETE /api/home/rows/collection:a", "PUT /api/home/layout")
        }

        test("rows that can't be saved return to their places with a message") {
            val server = FakeServer().apply { answerHome(home(layout = usualRows)) }
            val answer = CompletableDeferred<Unit>()
            server.bodies["/api/home/layout"] = {
                answer.await()
                error("offline")
            }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.onRowsChange(usualRows.reversed())
                models.awaitModel<HomeScreenModel.Loaded> { it.rows == usualRows.reversed() }
                answer.complete(Unit)
                models.awaitModel<HomeScreenModel.Loaded> { it.message != null && it.rows == usualRows }.sections shouldBe loaded.sections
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

        test("something is played that the server chooses") {
            val server = FakeServer().apply { answerHome(home(layout = usualRows)) }
            val path = "/api/home/random"
            server.bodies[path] = { json.encodeToString(RandomTitle(MetadataId("a"), MediaLinkId("file"), "a")) }
            val played = CompletableDeferred<MediaLinkId>()
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes(), onPlay = { played.complete(it) })
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.onPlaySomething.shouldNotBeNull().invoke()
                played.await() shouldBe MediaLinkId("file")

                server.bodies[path] = { json.encodeToString(RandomTitle()) }
                loaded.onPlaySomething?.invoke()
                val nothing = models.awaitModel<HomeScreenModel.Loaded> { it.message != null }
                nothing.message shouldBe "There is nothing left that you haven't watched."
                nothing.onMessageShown()
                models.awaitModel<HomeScreenModel.Loaded> { it.message == null }
            }
        }

        test("an older server has neither rows to change nor something to play") {
            val server = FakeServer().apply { answerHome(home()) }
            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<HomeScreenModel.Loaded>()
                loaded.rows.shouldBeEmpty()
                loaded.onPlaySomething.shouldBeNull()
            }
        }

        test("a row only moves inside of the list") {
            val rows = listOf("a", "b", "c").map { HomeRow(it) }
            rows.move(1, -1).map { it.id } shouldContainExactly listOf("b", "a", "c")
            rows.move(1, 1).map { it.id } shouldContainExactly listOf("a", "c", "b")
            rows.move(0, -1) shouldBe rows
            rows.move(2, 1) shouldBe rows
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
