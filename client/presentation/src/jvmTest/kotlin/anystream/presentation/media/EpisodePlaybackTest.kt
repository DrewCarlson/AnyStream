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
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.api.EpisodeResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.UpNext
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

private fun SeasonResponse.play() = toPlayModel()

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

        test("a season plays what is up next") {
            val episode = episode(2, 3)
            val state = watched(episode, 10.minutes)
            val play = seasonResponse(1, upNext = UpNext(episode, state.mediaLinkId, state)).play().shouldNotBeNull()
            play.label shouldBe "Resume S2 E3"
            play.mediaLinkId shouldBe link(episode).id
            play.progress shouldBe 0.25f
            play.remaining shouldBe 30.minutes
        }

        test("an unknown runtime shows no progress") {
            val state = watched(episode(1, 1), 10.minutes, runtime = Duration.ZERO)
            val play = seasonResponse(1, upNext = UpNext(episode(1, 1), state.mediaLinkId, state)).play().shouldNotBeNull()
            play.label shouldBe "Resume S1 E1"
            play.progress.shouldBeNull()
            play.remaining.shouldBeNull()
        }

        test("an episode plays its first usable file") {
            val episode = episode(1, 1)
            val failed = link(episode, "failed", lifecycleState = "FAILED")
            val files = listOf(
                link(episode, "subtitle", descriptor = Descriptor.SUBTITLE),
                failed,
                link(episode, "ready", lifecycleState = "READY"),
            )

            fun play(mediaLinks: List<MediaLink>) = EpisodeResponse(episode, show("show"), mediaLinks = mediaLinks).toPlayModel()

            play(files).shouldNotBeNull().run {
                mediaLinkId shouldBe MediaLinkId("ready")
                label shouldBe "Play"
            }
            play(listOf(failed))?.mediaLinkId shouldBe failed.id
        }

        test("an episode resumes the file that was playing") {
            val episode = episode(1, 1)
            val response = EpisodeResponse(
                episode = episode,
                show = show("show"),
                mediaLinks = listOf(link(episode, "a"), link(episode, "b")),
                playbackState = watched(episode, 10.minutes, mediaLinkId = MediaLinkId("b")),
            )
            val play = response.toPlayModel().shouldNotBeNull()
            play.mediaLinkId shouldBe MediaLinkId("b")
            play.label shouldBe "Resume"
            // Older servers don't tell the positions of the others.
            response.toPlayModel(MediaLinkId("a")).shouldNotBeNull().label shouldBe "Play"
        }

        test("another version continues at the position that the server found for it") {
            val episode = episode(1, 1)
            val files = listOf("4k", "hd", "extended").map { link(episode, it) }
            val latest = watched(episode, 10.minutes, mediaLinkId = files[0].id)
            val response = EpisodeResponse(
                episode = episode,
                show = show("show"),
                mediaLinks = files,
                playbackState = latest,
                filePositions = mapOf(
                    files[0].id to latest,
                    files[1].id to latest,
                    files[2].id to latest.copy(mediaLinkId = files[2].id, position = 20.minutes),
                ),
            )
            response.toPlayModel(files[1].id).shouldNotBeNull().run {
                mediaLinkId shouldBe files[1].id
                remaining shouldBe 30.minutes
            }
            response.toPlayModel(files[2].id)?.remaining shouldBe 20.minutes
            response.toPlayModel(files[2].id, setOf(episode.id))?.label shouldBe "Play"
        }

        test("an episode that ended starts over") {
            val episode = episode(1, 1)
            val state = watched(episode, 10.minutes)
            val response = EpisodeResponse(
                episode = episode,
                show = show("show"),
                mediaLinks = listOf(link(episode)),
                playbackState = state.copy(position = state.runtime * .95),
            )
            response.toPlayModel().shouldNotBeNull().run {
                label shouldBe "Play"
                progress shouldBe null
            }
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
                watchedEpisodeIds = setOf(episode(1, 1).id),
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
            episodes.map { it.isWatched } shouldContainExactly listOf(true, false, false)
            episodes.map { it.progress } shouldContainExactly listOf(null, 0.25f, null)
            episodes.timeLabel shouldBe "1 hr 22 min · 30 min left"
            episodes.map { it.copy(isWatched = true) }.timeLabel shouldBe "1 hr 22 min"
            episodes.map { it.copy(isWatched = false, progress = null) }.timeLabel shouldBe "1 hr 22 min"
            episodes.map { it.copy(runtime = null) }.timeLabel shouldBe null
            // One file with both episodes.
            val shared = episodes.take(2).map { it.copy(mediaLinkId = firstLink, runtime = 42.minutes, isWatched = false) }
            shared.timeLabel shouldBe "42 min"
        }

        test("specials come after the other seasons") {
            listOf(season(0), season(2), season(1))
                .inViewingOrder()
                .map { it.seasonNumber } shouldContainExactly listOf(1, 2, 0)
        }
    })
