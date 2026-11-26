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
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeResponse
import anystream.models.api.NextUp
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.UpNext
import anystream.models.api.WatchlistItem
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardAction.RemoveFromWatching
import anystream.presentation.media.MediaCardAction.SetInWatchlist
import anystream.presentation.media.MediaCardAction.SetWatched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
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
    )
}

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
