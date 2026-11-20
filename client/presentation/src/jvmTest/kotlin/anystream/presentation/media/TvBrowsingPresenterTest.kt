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
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.UpNext
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class TvBrowsingPresenterTest :
    FunSpec({
        test("a show offers the episode that is up next") {
            val next = episode(2, 1)
            val loaded = load(TvShowResponse(show("show"), listOf(season(0), season(2), season(1)), upNext = UpNext(next, link(next).id)))
            loaded.seasons.map { it.seasonNumber } shouldContainExactly listOf(1, 2, 0)
            loaded.play?.label shouldBe "Play S2 E1"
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
