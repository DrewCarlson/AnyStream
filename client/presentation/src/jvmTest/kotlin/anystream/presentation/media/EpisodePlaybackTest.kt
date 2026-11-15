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

import anystream.models.Descriptor
import anystream.models.MediaLinkId
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.api.EpisodeResponse
import anystream.models.api.SeasonResponse
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.season
import anystream.presentation.seasonResponse
import anystream.presentation.show
import anystream.presentation.watched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private fun SeasonResponse.play() = findPlayTarget()?.toModel()

class EpisodePlaybackTest :
    FunSpec({
        test("an unwatched season starts with its first episode") {
            val play = seasonResponse(1).play().shouldNotBeNull()
            play.label shouldBe "Play S1 E1"
            play.mediaLinkId shouldBe link(episode(1, 1)).id
            play.progress.shouldBeNull()
            play.remaining.shouldBeNull()
        }

        test("a season starts with the first episode that has a file") {
            seasonResponse(1, available = 2..3).play()?.label shouldBe "Play S1 E2"
        }

        test("a season without files can't be played") {
            seasonResponse(1, available = IntRange.EMPTY).play().shouldBeNull()
            seasonResponse(1, episodes = 0).play().shouldBeNull()
        }

        test("a season resumes the episode watched last") {
            val play = seasonResponse(1, playbackState = watched(episode(1, 3), 10.minutes)).play().shouldNotBeNull()
            play.label shouldBe "Resume S1 E3"
            play.mediaLinkId shouldBe link(episode(1, 3)).id
            play.progress shouldBe 0.25f
            play.remaining shouldBe 30.minutes
        }

        test("resuming uses the file that was playing") {
            val state = watched(episode(1, 2), 10.minutes, mediaLinkId = MediaLinkId("other-version"))
            seasonResponse(1, playbackState = state).play()?.mediaLinkId shouldBe MediaLinkId("other-version")
        }

        test("a season continues after an episode that was watched to the end") {
            val state = watched(episode(1, 1), 36.minutes)
            seasonResponse(1, playbackState = state).play()?.label shouldBe "Play S1 E2"
        }

        test("continuing skips episodes without a file") {
            val season = seasonResponse(1, playbackState = watched(episode(1, 1), 40.minutes))
            val withoutSecond = SeasonResponse(
                show = season.show,
                season = season.season,
                episodes = season.episodes,
                mediaLinkMap = season.mediaLinkMap - episode(1, 2).id,
                playbackState = season.playbackState,
            )
            withoutSecond.play()?.label shouldBe "Play S1 E3"
        }

        test("the last episode stays resumable when nothing follows") {
            seasonResponse(1, playbackState = watched(episode(1, 3), 39.minutes)).play()?.label shouldBe "Resume S1 E3"
        }

        test("a position of an episode that lost its file is ignored") {
            val state = watched(episode(1, 3), 10.minutes)
            seasonResponse(1, available = 1..2, playbackState = state).play()?.label shouldBe "Play S1 E1"
        }

        test("an unknown runtime shows no progress") {
            val state = watched(episode(1, 1), 10.minutes, runtime = Duration.ZERO)
            val play = seasonResponse(1, playbackState = state).play().shouldNotBeNull()
            play.label shouldBe "Resume S1 E1"
            play.progress.shouldBeNull()
            play.remaining.shouldBeNull()
        }

        test("an episode plays its first usable file") {
            val episode = episode(1, 1)
            val response = EpisodeResponse(
                episode = episode,
                show = show("show"),
                mediaLinks = listOf(
                    link(episode, "subtitle", descriptor = Descriptor.SUBTITLE),
                    link(episode, "missing", lifecycleState = "MISSING"),
                    link(episode, "ready", lifecycleState = "READY"),
                ),
                playbackState = watched(episode, 10.minutes, mediaLinkId = MediaLinkId("missing")),
            )
            val play = response.findPlayTarget()?.toModel().shouldNotBeNull()
            play.mediaLinkId shouldBe MediaLinkId("ready")
            play.label shouldBe "Play"
        }

        test("an episode resumes the file that was playing") {
            val episode = episode(1, 1)
            val response = EpisodeResponse(
                episode = episode,
                show = show("show"),
                mediaLinks = listOf(link(episode, "a"), link(episode, "b")),
                playbackState = watched(episode, 10.minutes, mediaLinkId = MediaLinkId("b")),
            )
            val play = response.findPlayTarget()?.toModel().shouldNotBeNull()
            play.mediaLinkId shouldBe MediaLinkId("b")
            play.label shouldBe "Resume"
        }

        test("episodes are listed in order with what is known about them") {
            val season = seasonResponse(1, available = 1..2, playbackState = watched(episode(1, 2), 10.minutes))
            val firstLink = link(episode(1, 1)).id
            val withStreams = SeasonResponse(
                show = season.show,
                season = season.season,
                episodes = season.episodes,
                mediaLinkMap = season.mediaLinkMap,
                playbackState = season.playbackState,
                streamEncodings = mapOf(
                    firstLink to listOf(
                        StreamEncoding(
                            id = StreamEncodingId("video"),
                            codecName = "h264",
                            type = StreamEncodingType.VIDEO,
                            duration = 42.minutes,
                            mediaLinkId = firstLink,
                            default = true,
                        ),
                    ),
                ),
            )

            val episodes = withStreams.toEpisodeModels()

            episodes.map { it.episode.number } shouldContainExactly listOf(1, 2, 3)
            episodes.map { it.mediaLinkId } shouldContainExactly listOf(firstLink, link(episode(1, 2)).id, null)
            episodes.map { it.runtime } shouldContainExactly listOf(42.minutes, 40.minutes, null)
            episodes.map { it.progress } shouldContainExactly listOf(null, 0.25f, null)
        }

        test("specials come after the other seasons") {
            listOf(season(0), season(2), season(1))
                .inViewingOrder()
                .map { it.seasonNumber } shouldContainExactly listOf(1, 2, 0)
        }

        test("specials are not next to other seasons") {
            val seasons = listOf(season(0), season(1), season(3))
            seasons.seasonBefore(1).shouldBeNull()
            seasons.seasonBefore(3)?.seasonNumber shouldBe 1
            seasons.seasonAfter(1)?.seasonNumber shouldBe 3
            seasons.seasonAfter(3).shouldBeNull()
            seasons.seasonBefore(0).shouldBeNull()
            seasons.seasonAfter(0).shouldBeNull()
        }
    })
