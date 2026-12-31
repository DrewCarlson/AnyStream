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
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.WantedState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.SeasonWanted
import anystream.models.api.TvShowResponse
import anystream.models.api.UpNext
import anystream.models.api.WantedStatus
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.core.LastLoaded
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.seasonResponse
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow

class TvBrowsingPresenterTest :
    FunSpec({
        test("a show offers the episode that is up next") {
            val next = episode(2, 1)
            val loaded = load(TvShowResponse(show("show"), listOf(season(0), season(2), season(1)), upNext = UpNext(next, link(next).id)))
            loaded.seasons.map { it.seasonNumber } shouldContainExactly listOf(1, 2, 0)
            loaded.play?.label shouldBe "Play S2 E1"
        }

        test("a show lists the season that is up next, and others when they are chosen") {
            val server = FakeServer()
            val next = episode(2, 1)
            val show = TvShowResponse(show("show"), listOf(season(1), season(2)), upNext = UpNext(next, link(next).id))
            server.bodies["/api/media/id"] = { json.encodeToString<MediaLookupResponse>(show) }
            server.bodies["/api/media/s2"] = { json.encodeToString<MediaLookupResponse>(seasonResponse(2, episodes = 2)) }
            val lastLoaded = LastLoaded()
            val props = MediaScreenProps(MetadataId("id"), server.changes(), lastLoaded)

            fun open(block: suspend (StateFlow<Any>) -> Unit) {
                val presenter = MediaScreenPresenter(server.client())
                present({ presenter.model(props) }, block)
            }
            open { models ->
                val first = models.awaitModel<MediaScreenModel.Loaded>().seasonEpisodes.shouldNotBeNull()
                first.season.id shouldBe season(2).id
                first.episodes.shouldBeNull()
                server.seasonLoads() shouldBe 0
                first.onShown()
                models.awaitModel<MediaScreenModel.Loaded> { it.seasonEpisodes?.episodes?.size == 2 }

                first.onSelect(season(1).id)
                val failed = models.awaitModel<MediaScreenModel.Loaded> { it.seasonEpisodes?.hasFailed == true }
                failed.seasonEpisodes?.season?.id shouldBe season(1).id
                server.bodies["/api/media/s1"] = { json.encodeToString<MediaLookupResponse>(seasonResponse(1)) }
                failed.seasonEpisodes?.onRetry?.invoke()
                models.awaitModel<MediaScreenModel.Loaded> { it.seasonEpisodes?.episodes?.size == 3 }
            }
            // Returning to the page shows the same season at once.
            open { models ->
                val kept = models.awaitModel<MediaScreenModel.Loaded>().seasonEpisodes.shouldNotBeNull()
                kept.season.id shouldBe season(1).id
                kept.episodes?.size shouldBe 3
            }
        }

        test("the listed season says which of its episodes wait") {
            val server = FakeServer()
            val show = TvShowResponse(show("show"), listOf(season(1)))
            val waiting = WantedStatus(WantedState.WAITING)
            val season = seasonResponse(1).run {
                SeasonResponse(
                    this.show,
                    this.season,
                    episodes,
                    wanted = SeasonWanted(mapOf(episodes[1].id to waiting), isMonitored = true),
                )
            }
            server.bodies["/api/media/id"] = { json.encodeToString<MediaLookupResponse>(show) }
            server.bodies["/api/media/s1"] = { json.encodeToString<MediaLookupResponse>(season) }
            val presenter = MediaScreenPresenter(server.client())
            val props = MediaScreenProps(MetadataId("id"), server.changes(), LastLoaded())
            present({ presenter.model(props) }) { models ->
                val listed = models.awaitModel<MediaScreenModel.Loaded>().seasonEpisodes.shouldNotBeNull()
                listed.statuses shouldBe emptyMap()
                listed.onShown()
                val loaded = models.awaitModel<MediaScreenModel.Loaded> { it.seasonEpisodes?.episodes != null }
                loaded.seasonEpisodes?.statuses shouldBe mapOf(season.episodes[1].id to waiting)
            }
        }

        test("a marked episode of the listed season is shown at once") {
            val server = FakeServer()
            val listed = seasonResponse(1)
            val states = listed.episodes.associate { it.id to UserMediaState() }
            val response = SeasonResponse(listed.show, listed.season, listed.episodes, listed.mediaLinkMap, userStates = states)
            val show = TvShowResponse(show("show"), listOf(season(1)), userStates = mapOf(show("show").id to UserMediaState()))
            server.bodies["/api/media/id"] = { json.encodeToString<MediaLookupResponse>(show) }
            server.bodies["/api/media/s1"] = { json.encodeToString<MediaLookupResponse>(response) }
            val saved = CompletableDeferred<String>()
            server.bodies["/api/media/s1e2/watched"] = { saved.await() }
            val presenter = MediaScreenPresenter(server.client())
            val props = MediaScreenProps(MetadataId("id"), server.changes())
            present({ presenter.model(props) }) { models ->
                models
                    .awaitModel<MediaScreenModel.Loaded>()
                    .seasonEpisodes
                    ?.onShown
                    ?.invoke()
                val loaded = models.awaitModel<MediaScreenModel.Loaded> { it.seasonEpisodes?.episodes != null }
                loaded.onSetWatched.shouldNotBeNull()(episode(1, 2).id, true)
                models.awaitModel<MediaScreenModel.Loaded> { model ->
                    model.seasonEpisodes
                        ?.episodes
                        .orEmpty()
                        .filter { it.isWatched }
                        .map { it.episode.number } == listOf(2)
                }
            }
        }

        test("marking the last episode of a season keeps its list until the page is opened again") {
            val server = FakeServer()
            val last = episode(1, 3)
            val next = episode(2, 1)
            val seasons = listOf(season(1), season(2))
            val states = mapOf(show("show").id to UserMediaState())

            fun answerShow(upNext: Episode) {
                val show = TvShowResponse(show("show"), seasons, upNext = UpNext(upNext, link(upNext).id), userStates = states)
                server.bodies["/api/media/id"] = { json.encodeToString<MediaLookupResponse>(show) }
            }
            answerShow(last)
            server.bodies["/api/media/${last.id}/watched"] = { "" }
            val client = server.client()
            val presenter = MediaScreenPresenter(client)
            val props = MediaScreenProps(MetadataId("id"), server.changes(client), LastLoaded())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded>()
                loaded.seasonEpisodes?.season?.id shouldBe season(1).id
                answerShow(next)
                loaded.onSetWatched.shouldNotBeNull()(last.id, true)
                val marked = models.awaitModel<MediaScreenModel.Loaded> { it.play?.label == "Play S2 E1" }
                marked.seasonEpisodes?.season?.id shouldBe season(1).id
            }
            present({ presenter.model(props) }) { models ->
                models
                    .awaitModel<MediaScreenModel.Loaded>()
                    .seasonEpisodes
                    ?.season
                    ?.id shouldBe season(2).id
            }
        }

        test("a show without any file can't be played") {
            load(TvShowResponse(show("show"), listOf(season(1)))).play.shouldBeNull()
        }

        test("an episode links to its neighbors") {
            val loaded = load(
                EpisodeResponse(
                    episode = episode(2, 1),
                    show = show("show"),
                    mediaLinks = listOf(link(episode(2, 1))),
                    previousEpisode = episode(1, 3),
                    nextEpisode = episode(2, 2),
                ),
            )
            loaded.play?.label shouldBe "Play"
            loaded.previousEpisode?.id shouldBe episode(1, 3).id
            loaded.nextEpisode?.id shouldBe episode(2, 2).id
        }
    })

private fun FakeServer.seasonLoads() = requests.count { it.url.encodedPath == "/api/media/s2" }

private suspend fun load(response: MediaLookupResponse): MediaScreenModel.Loaded {
    val server = FakeServer()
    server.bodies["/api/media/id"] = { json.encodeToString(response) }
    val presenter = MediaScreenPresenter(server.client())
    lateinit var loaded: MediaScreenModel.Loaded
    val props = MediaScreenProps(MetadataId("id"), server.changes())
    present({ presenter.model(props) }) { models ->
        loaded = models.awaitModel<MediaScreenModel.Loaded>()
    }
    return loaded
}
