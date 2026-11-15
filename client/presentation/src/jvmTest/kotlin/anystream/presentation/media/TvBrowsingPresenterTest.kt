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
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.TvSeason
import anystream.models.api.CurrentlyWatching
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.seasonResponse
import anystream.presentation.show
import anystream.presentation.watched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class TvBrowsingPresenterTest :
    FunSpec({
        test("a show offers its first episode when nothing was watched") {
            val server = FakeServer()
            server.addShow(season(0), season(2), season(1))
            server.addWatching()
            server.add(seasonResponse(1))

            server.presentMedia("show") { models ->
                val loaded = models.awaitLoaded { it.play is PlayModel.Ready }
                loaded.seasons.map { it.seasonNumber } shouldContainExactly listOf(1, 2, 0)
                loaded.play.label() shouldBe "Play S1 E1"
            }
        }

        test("a show resumes the episode watched last") {
            val server = FakeServer()
            val state = watched(episode(2, 3), 10.minutes)
            server.addShow(season(1), season(2))
            server.addWatching(state)
            server.add(seasonResponse(1))
            server.add(seasonResponse(2, playbackState = state))

            server.presentMedia("show") { models ->
                models.awaitLoaded { it.play is PlayModel.Ready }.play.label() shouldBe "Resume S2 E3"
            }
        }

        test("a show skips seasons without files") {
            val server = FakeServer()
            server.addShow(season(1), season(2))
            server.addWatching()
            server.add(seasonResponse(1, available = IntRange.EMPTY))
            server.add(seasonResponse(2))

            server.presentMedia("show") { models ->
                models.awaitLoaded { it.play is PlayModel.Ready }.play.label() shouldBe "Play S2 E1"
            }
        }

        test("a show without any file can't be played") {
            val server = FakeServer()
            server.addShow(season(1))
            server.addWatching()
            server.add(seasonResponse(1, available = IntRange.EMPTY))

            server.presentMedia("show") { models ->
                models.awaitLoaded { it.play == PlayModel.Unavailable }
            }
        }

        test("a show stays usable while the episode to play can't be found") {
            val server = FakeServer()
            server.addShow(season(1))
            server.addWatching()

            server.presentMedia("show") { models ->
                val failed = models.awaitLoaded { it.play is PlayModel.LoadingFailed }
                failed.seasons.size shouldBe 1
                server.add(seasonResponse(1))
                failed.play.shouldBeInstanceOf<PlayModel.LoadingFailed>().onRetry()
                models.awaitLoaded { it.play is PlayModel.Ready }.play.label() shouldBe "Play S1 E1"
            }
        }

        test("an episode is shown before its neighbors are known") {
            val server = FakeServer()
            val season = CompletableDeferred<String>()
            server.addEpisode(1, 2)
            server.bodies["/api/media/s1"] = { season.await() }

            server.presentMedia("s1e2") { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded>()
                loaded.play.label() shouldBe "Play"
                loaded.nextEpisode.shouldBeNull()
                season.complete(json.encodeToString<MediaLookupResponse>(seasonResponse(1)))
                val complete = models.awaitLoaded { it.nextEpisode != null }
                complete.previousEpisode?.id shouldBe episode(1, 1).id
                complete.nextEpisode?.id shouldBe episode(1, 3).id
            }
        }

        test("the episodes around a season are in the seasons next to it") {
            val server = FakeServer()
            server.addEpisode(2, 1)
            server.addShow(season(0), season(1), season(2), season(3))
            server.add(seasonResponse(1))
            server.add(seasonResponse(2, episodes = 1))
            server.add(seasonResponse(3))

            server.presentMedia("s2e1") { models ->
                val loaded = models.awaitLoaded { it.nextEpisode != null }
                loaded.previousEpisode?.id shouldBe episode(1, 3).id
                loaded.nextEpisode?.id shouldBe episode(3, 1).id
            }
        }
    })

private fun PlayModel.label(): String = shouldBeInstanceOf<PlayModel.Ready>().label

private suspend fun FakeServer.presentMedia(
    id: String,
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val presenter = MediaScreenPresenter(client())
    present({ presenter.model(MediaScreenProps(MetadataId(id))) }, block)
}

private suspend fun StateFlow<Any>.awaitLoaded(predicate: (MediaScreenModel.Loaded) -> Boolean): MediaScreenModel.Loaded =
    withTimeout(5.seconds) { first { it is MediaScreenModel.Loaded && predicate(it) } as MediaScreenModel.Loaded }

private fun FakeServer.add(season: SeasonResponse) {
    bodies["/api/media/${season.season.id.value}"] = { json.encodeToString<MediaLookupResponse>(season) }
}

private fun FakeServer.addShow(vararg seasons: TvSeason) {
    bodies["/api/media/show"] = { json.encodeToString<MediaLookupResponse>(TvShowResponse(show("show"), seasons.toList())) }
}

private fun FakeServer.addEpisode(
    season: Int,
    number: Int,
) {
    val episode = episode(season, number)
    val response = EpisodeResponse(episode, show("show"), mediaLinks = listOf(link(episode)))
    bodies["/api/media/${episode.id.value}"] = { json.encodeToString<MediaLookupResponse>(response) }
}

private fun FakeServer.addWatching(state: PlaybackState? = null) {
    val watching = CurrentlyWatching(
        playbackStates = listOfNotNull(state),
        movies = emptyMap(),
        tvShows = if (state == null) emptyMap() else mapOf(state.id to (episode(2, 3) to show("show"))),
        tvSeasons = emptyList(),
    )
    bodies["/api/home/watching"] = { json.encodeToString(watching) }
}
