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
package anystream.presentation.media

import anystream.client.json
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.UpNext
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.seasonResponse
import anystream.presentation.show
import anystream.presentation.watched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val watchedState = UserMediaState(watchedAt = Instant.fromEpochSeconds(1))
private val seasonId = season(1).id
private val firstEpisode = episode(1, 1).id
private val secondEpisode = episode(1, 2).id

private fun seasonWith(watchedEpisodes: IntRange): SeasonResponse {
    val season = seasonResponse(1)
    return SeasonResponse(
        show = season.show,
        season = season.season,
        episodes = season.episodes,
        mediaLinkMap = season.mediaLinkMap,
        userStates = season.episodes.associate { it.id to if (it.number in watchedEpisodes) watchedState else UserMediaState() } +
            (seasonId to UserMediaState(unwatchedCount = 3 - watchedEpisodes.count())),
    )
}

private fun FakeServer.titleIs(response: MediaLookupResponse) {
    bodies["/api/media/id"] = { json.encodeToString(response) }
}

private fun FakeServer.marks() =
    requests.filter { it.url.encodedPath.endsWith("/watched") }.map { "${it.method.value} ${it.url.encodedPath}" }

private fun MediaScreenModel.Loaded.watchedEpisodes() = episodes.filter { it.isWatched }.map { it.episode.number }

class WatchedChangesTest :
    FunSpec({
        test("a marked episode is shown at once and replaced by what the server knows") {
            val server = FakeServer()
            server.titleIs(seasonWith(IntRange.EMPTY))
            val answer = CompletableDeferred<String>()
            server.bodies["/api/media/${firstEpisode.value}/watched"] = { answer.await() }
            server.openTitle { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded>()
                loaded.isWatched shouldBe false
                loaded.onSetWatched.shouldNotBeNull()(firstEpisode, true)
                val marked = models.awaitModel<MediaScreenModel.Loaded> { it.watchedEpisodes() == listOf(1) }
                marked.userStates[seasonId]?.unwatchedCount shouldBe 2

                server.titleIs(seasonWith(1..2))
                answer.complete("")
                models.awaitModel<MediaScreenModel.Loaded> { it.watchedEpisodes() == listOf(1, 2) }
            }
            server.marks() shouldContainExactly listOf("PUT /api/media/s1e1/watched")
        }

        test("a mark that failed is undone with a message") {
            val server = FakeServer()
            server.titleIs(seasonWith(1..1))
            server.openTitle { models ->
                models.awaitModel<MediaScreenModel.Loaded>().onSetWatched.shouldNotBeNull()(seasonId, true)
                val failed = models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null }
                failed.feedback?.title shouldBe "Couldn't mark as watched"
                failed.watchedEpisodes() shouldContainExactly listOf(1)
                failed.isWatched shouldBe false
            }
        }

        test("several marks are sent in order and loaded once, a failed one doesn't undo the others") {
            val server = FakeServer()
            server.titleIs(seasonWith(IntRange.EMPTY))
            val answer = CompletableDeferred<String>()
            server.bodies["/api/media/s1/watched"] = { answer.await() }
            server.bodies["/api/media/${secondEpisode.value}/watched"] = { "" }
            server.openTitle { models ->
                val setWatched = models.awaitModel<MediaScreenModel.Loaded>().onSetWatched.shouldNotBeNull()
                setWatched(seasonId, true)
                models.awaitModel<MediaScreenModel.Loaded> { it.watchedEpisodes() == listOf(1, 2, 3) }.isWatched shouldBe true
                setWatched(secondEpisode, false)
                setWatched(firstEpisode, false)
                models.awaitModel<MediaScreenModel.Loaded> { it.watchedEpisodes() == listOf(3) }.isWatched shouldBe false

                server.titleIs(seasonWith(3..3))
                answer.complete("")
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null }
                models.awaitModel<MediaScreenModel.Loaded> { it.userStates[seasonId]?.unwatchedCount == 2 }
                // The first load and the one after all marks.
                withTimeout(5.seconds) { while (server.loads() < 2) delay(5.milliseconds) }
            }
            server.marks() shouldContainExactly
                listOf("PUT /api/media/s1/watched", "DELETE /api/media/s1e2/watched", "DELETE /api/media/s1e1/watched")
            server.loads() shouldBe 2
        }

        test("a mark is sent even if the screen is left") {
            val server = FakeServer()
            server.titleIs(seasonWith(IntRange.EMPTY))
            val first = CompletableDeferred<String>()
            server.bodies["/api/media/s1e1/watched"] = { first.await() }
            server.bodies["/api/media/s1e2/watched"] = { "" }
            server.openTitle { models ->
                val setWatched = models.awaitModel<MediaScreenModel.Loaded>().onSetWatched.shouldNotBeNull()
                setWatched(firstEpisode, true)
                setWatched(secondEpisode, true)
            }
            first.complete("")
            server.marks() shouldContainExactly listOf("PUT /api/media/s1e1/watched", "PUT /api/media/s1e2/watched")
        }

        test("marking a show covers its regular seasons with files") {
            val states = TvShowResponse(
                show("show"),
                listOf(season(0), season(1), season(2)),
                userStates = mapOf(
                    show("show").id to UserMediaState(unwatchedCount = 5),
                    season(0).id to UserMediaState(unwatchedCount = 1),
                    season(1).id to UserMediaState(unwatchedCount = 5),
                    season(2).id to UserMediaState(),
                ),
            ).watchedStatesWith(listOf(mark(show("show").id, true)))
            states.mapKeys { it.key.value }.mapValues { it.value.unwatchedCount } shouldBe
                mapOf("show" to 0, "s0" to 1, "s1" to 0, "s2" to null)
        }

        test("a season is only left with the episodes that are still to come") {
            val inFuture = Clock.System.now() + 7.days
            val aired = episode(1, 1, airDate = Instant.fromEpochSeconds(1))
            val withFile = episode(1, 2, airDate = inFuture)
            val coming = listOf(episode(1, 3, airDate = inFuture), episode(1, 4))
            val episodes = coming + withFile + aired
            val season = SeasonResponse(
                show = show("show"),
                season = season(1),
                episodes = episodes,
                mediaLinkMap = mapOf(withFile.id to link(withFile)),
                userStates = episodes.associate { it.id to UserMediaState() } + (seasonId to UserMediaState(unwatchedCount = 1)),
            )
            listOf(seasonId, show("show").id).forEach { id ->
                val states = season.watchedStatesWith(listOf(mark(id, true)))
                episodes.filter { states[it.id]?.isWatched == true } shouldContainExactly listOf(withFile, aired)
                states[seasonId]?.unwatchedCount shouldBe 0
            }
            season.watchedStatesWith(listOf(mark(coming[0].id, true)))[coming[0].id]?.isWatched shouldBe true
            listOf(coming[0] to false, withFile to true, aired to true).forEach { (episode, isMarked) ->
                val links = if (episode == withFile) listOf(link(episode)) else emptyList()
                val response = EpisodeResponse(episode, show("show"), links, userStates = mapOf(episode.id to UserMediaState()))
                response.watchedStatesWith(listOf(mark(seasonId, true)))[episode.id]?.isWatched shouldBe isMarked
            }
        }

        test("changes of other titles are only applied where they matter") {
            val show = TvShowResponse(
                show("show"),
                listOf(season(1), season(2)),
                userStates = mapOf(
                    show("show").id to UserMediaState(unwatchedCount = 5),
                    season(1).id to UserMediaState(unwatchedCount = 3),
                    season(2).id to UserMediaState(unwatchedCount = 2),
                ),
            )
            show.watchedStatesWith(listOf(mark(MetadataId("other"), true))) shouldBe show.userStates
            show
                .watchedStatesWith(listOf(mark(season(1).id, true)))
                .mapKeys { it.key.value }
                .mapValues { it.value.unwatchedCount } shouldBe mapOf("show" to 2, "s1" to 0, "s2" to 2)
        }

        test("a season and its show are partly watched until all or nothing is") {
            val seasonResponse = seasonWith(IntRange.EMPTY)

            fun seasonAfter(vararg marks: WatchedChanges.Entry) =
                seasonResponse.watchedStatesWith(marks.toList()).getValue(seasonId).isPartlyWatched
            seasonAfter(mark(firstEpisode, true)) shouldBe true
            seasonAfter(mark(firstEpisode, true), mark(firstEpisode, false)) shouldBe false
            seasonAfter(mark(firstEpisode, true), mark(seasonId, true)) shouldBe false

            val show = TvShowResponse(
                show("show"),
                listOf(season(1), season(2)),
                userStates = mapOf(
                    show("show").id to UserMediaState(unwatchedCount = 5),
                    season(1).id to UserMediaState(unwatchedCount = 3),
                    season(2).id to UserMediaState(unwatchedCount = 2),
                ),
            )

            fun showAfter(vararg marks: WatchedChanges.Entry) =
                show.watchedStatesWith(marks.toList()).getValue(show("show").id).isPartlyWatched
            showAfter(mark(season(1).id, true)) shouldBe true
            showAfter(mark(season(1).id, true), mark(season(2).id, true)) shouldBe false
            showAfter(mark(season(1).id, true), mark(show("show").id, false)) shouldBe false
        }

        test("the watchlist is changed at once, which leaves the position alone") {
            val server = FakeServer()

            fun answer(inWatchlist: Boolean?) =
                server.titleIs(
                    TvShowResponse(
                        show("show"),
                        listOf(season(1)),
                        upNext = UpNext(episode(1, 1), link(episode(1, 1)).id, watched(episode(1, 1), 10.minutes)),
                        userStates = mapOf(show("show").id to UserMediaState(unwatchedCount = 3)),
                        inWatchlist = inWatchlist,
                    ),
                )
            answer(false)
            val saved = CompletableDeferred<String>()
            server.bodies["/api/watchlist/show"] = { saved.await() }
            server.openTitle { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded>()
                loaded.isInWatchlist shouldBe false
                loaded.onSetInWatchlist(true)
                val listed = models.awaitModel<MediaScreenModel.Loaded> { it.isInWatchlist == true }
                listed.play shouldBe loaded.play
                listed.play?.label shouldBe "Resume S1 E1"
                listed.userStates shouldBe loaded.userStates

                listed.onSetInWatchlist(false)
                models.awaitModel<MediaScreenModel.Loaded> { it.isInWatchlist == false }
                server.bodies["/api/watchlist/show"] = { error("offline") }
                answer(true)
                saved.complete("")
                val failed = models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null }
                failed.feedback?.title shouldBe "Couldn't remove it from your watchlist"
                failed.isInWatchlist shouldBe true
            }
        }

        test("seasons, episodes and titles of older servers have no watchlist") {
            val server = FakeServer()
            listOf(
                seasonWith(IntRange.EMPTY),
                EpisodeResponse(episode(1, 1), show("show")),
                TvShowResponse(show("show"), emptyList()),
            ).forEach { response ->
                server.titleIs(response)
                server.openTitle { it.awaitModel<MediaScreenModel.Loaded>().isInWatchlist.shouldBeNull() }
            }
        }

        test("the episodes before one are marked by the server") {
            val server = FakeServer()
            val episode = episode(1, 2)

            fun response(previous: Episode?) =
                EpisodeResponse(
                    episode = episode,
                    show = show("show"),
                    mediaLinks = listOf(link(episode)),
                    previousEpisode = previous,
                    userStates = mapOf(episode.id to UserMediaState()),
                )
            server.titleIs(response(previous = null))
            server.openTitle { it.awaitModel<MediaScreenModel.Loaded>().onMarkPreviousWatched.shouldBeNull() }

            server.titleIs(response(previous = episode(1, 1)))
            server.openTitle { models ->
                models.awaitModel<MediaScreenModel.Loaded>().onMarkPreviousWatched.shouldNotBeNull()()
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback?.title == "Couldn't mark earlier episodes as watched" }
                server.bodies["/api/media/id/previous/watched"] = { "" }
                models.awaitModel<MediaScreenModel.Loaded>().onMarkPreviousWatched.shouldNotBeNull()()
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback?.title == "Earlier episodes marked as watched" }
            }
            server.marks().toSet() shouldBe setOf("PUT /api/media/id/previous/watched")
        }

        test("older servers offer neither marks nor starting over") {
            val server = FakeServer()
            val episode = episode(1, 1)
            server.titleIs(
                EpisodeResponse(episode, show("show"), listOf(link(episode)), playbackState = watched(episode, 10.minutes)),
            )
            server.openTitle { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded>()
                loaded.play?.label shouldBe "Resume"
                loaded.isWatched.shouldBeNull()
                loaded.onSetWatched.shouldBeNull()
                loaded.onStartOver.shouldBeNull()
            }
        }

        test("starting over forgets the position before playing and keeps the mark") {
            val server = FakeServer()
            val episode = episode(1, 1)

            fun response(state: UserMediaState) =
                EpisodeResponse(
                    episode = episode,
                    show = show("show"),
                    mediaLinks = listOf(link(episode)),
                    playbackState = watched(episode, 10.minutes),
                    userStates = mapOf(episode.id to state),
                )
            server.titleIs(response(watchedState.copy(progress = .25f)))
            val played = mutableListOf<MediaLinkId>()
            server.openTitle(played::add) { models ->
                models.awaitModel<MediaScreenModel.Loaded>().onStartOver.shouldNotBeNull()()
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback?.title == "Couldn't start over" }
                played.shouldBeEmpty()

                server.bodies["/api/media/s1e1/watched"] = { "" }
                models.awaitModel<MediaScreenModel.Loaded>().onStartOver.shouldNotBeNull()()
                withTimeout(5.seconds) { while (played.isEmpty()) delay(5.milliseconds) }
            }
            played shouldContainExactly listOf(link(episode).id)
            server.requests
                .filter { it.url.encodedPath.endsWith("/watched") }
                .map { it.method }
                .toSet() shouldBe setOf(HttpMethod.Put)
        }
    })

private fun mark(
    mediaId: MetadataId,
    isWatched: Boolean,
) = WatchedChanges.Entry(MediaCardAction.SetWatched(mediaId, isWatched))

private fun FakeServer.loads() = requests.count { it.url.encodedPath == "/api/media/id" }

private suspend fun FakeServer.openTitle(
    onPlay: (MediaLinkId) -> Unit = {},
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val presenter = MediaScreenPresenter(client())
    val props = MediaScreenProps(MetadataId("id"), changes(), onPlay = onPlay)
    present({ presenter.model(props) }, block)
}
