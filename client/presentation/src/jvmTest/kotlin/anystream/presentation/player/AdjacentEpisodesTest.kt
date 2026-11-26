/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.player

import anystream.client.json
import anystream.models.Descriptor
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.UpNext
import anystream.presentation.FakeServer
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private fun AdjacentEpisodes.withoutCards() = copy(next = next?.copy(card = null))

class AdjacentEpisodesTest :
    FunSpec({
        test("episodes without a file are skipped by the server") {
            val metadata = EpisodeResponse(
                episode = episode(1, 3),
                show = show("show"),
                previousEpisode = episode(1, 2),
                nextEpisode = episode(1, 4),
                previousPlayable = UpNext(episode(1, 1), link(episode(1, 1)).id),
                nextPlayable = UpNext(episode(2, 1), link(episode(2, 1)).id),
            )
            val found = FakeServer().client().library.findAdjacentEpisodes(metadata)
            found.next?.card?.run { listOf(title, subtitle, showId) } shouldBe listOf("show", "S2 E1 · Episode 1", show("show").id)
            found.withoutCards() shouldBe
                AdjacentEpisodes(
                    previous = PlayNext(link(episode(1, 1)).id, "S1 E1 · Episode 1"),
                    next = PlayNext(link(episode(2, 1)).id, "S2 E1 · Episode 1"),
                )
        }

        test("older servers are asked for the files") {
            val next = episode(1, 3)
            val previous = episode(1, 1)
            val server = FakeServer()

            fun respond(response: EpisodeResponse) {
                server.bodies["/api/media/${response.episode.id.value}"] = { json.encodeToString<MediaLookupResponse>(response) }
            }
            respond(EpisodeResponse(next, show("show"), listOf(link(next))))
            respond(EpisodeResponse(previous, show("show"), listOf(link(previous, descriptor = Descriptor.SUBTITLE))))
            val metadata = EpisodeResponse(episode(1, 2), show("show"), previousEpisode = previous, nextEpisode = next)
            server
                .client()
                .library
                .findAdjacentEpisodes(metadata)
                .withoutCards() shouldBe
                AdjacentEpisodes(next = PlayNext(link(next).id, "S1 E3 · Episode 3"))
        }

        test("nothing is offered when the lookup fails") {
            val metadata = EpisodeResponse(episode(1, 2), show("show"), nextEpisode = episode(1, 3))
            FakeServer().client().library.findAdjacentEpisodes(metadata) shouldBe AdjacentEpisodes()
        }
    })
