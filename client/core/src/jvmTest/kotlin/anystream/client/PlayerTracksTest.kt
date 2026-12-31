/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.client

import anystream.client.PlayerTracks.SubtitleStatus
import anystream.client.api.InMemoryDataStore
import anystream.client.api.StreamApiClient
import anystream.client.api.fakeCore
import anystream.client.api.respondJson
import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.PlaybackLimits
import anystream.models.PlaybackSource
import anystream.models.SubtitleCue
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class PlayerTracksTest :
    FunSpec({
        val linkId = MediaLinkId("link")

        fun track(id: String) = SubtitleTrack(id, "subrip", url = "https://test.local/subtitles/$id?token=t")

        val source = PlaybackSource(
            url = "/media",
            mimeType = "video/mp4",
            audioTrack = 0,
            audioTracks = listOf(AudioTrack(0, "aac"), AudioTrack(1, "aac")),
            subtitleTracks = listOf(track("one"), track("two"), SubtitleTrack("image", "hdmv_pgs_subtitle", isImage = true)),
            subtitleTrack = "one",
            canBurnSubtitles = true,
        )
        val burnedSource = source.copy(subtitleTrack = "image", burnedSubtitle = "image")

        class Fixture(
            val tracks: PlayerTracks,
            /** Track and position of every request for subtitles. */
            val loaded: Channel<Pair<String, Long>>,
            val remembered: Channel<TrackChoice>,
            /** Answers without all the cues until this is 0, and fails below. */
            var incompleteAnswers: Int = 0,
            var position: Duration = 5.minutes,
        ) {
            fun begin(source: PlaybackSource) = tracks.begin(linkId, "token", source) { position }

            suspend fun awaitStatus(status: SubtitleStatus) = tracks.state.first { it.subtitleStatus == status }

            suspend fun currentCues() =
                tracks
                    .visibleCues(
                        MutableStateFlow(1.seconds),
                        MutableStateFlow(false),
                        MutableStateFlow(1f),
                    ).first()
                    .map(SubtitleCue::text)
        }

        suspend fun withTracks(block: suspend Fixture.() -> Unit) {
            val loaded = Channel<Pair<String, Long>>(Channel.UNLIMITED)
            val remembered = Channel<TrackChoice>(Channel.UNLIMITED)
            lateinit var fixture: Fixture
            val (core) = fakeCore { request ->
                if (request.method == HttpMethod.Put) {
                    remembered.send(json.decodeFromString(request.body.toByteArray().decodeToString()))
                    respondJson("")
                } else {
                    val id = request.url.segments.last()
                    loaded.send(id to request.url.parameters["position"]!!.toLong())
                    if (fixture.incompleteAnswers < 0) return@fakeCore respondJson("", HttpStatusCode.InternalServerError)
                    val isComplete = fixture.incompleteAnswers == 0
                    if (!isComplete) fixture.incompleteAnswers -= 1
                    val cues = listOf(SubtitleCue(1.seconds, 2.seconds, "$id $isComplete"))
                    respondJson(json.encodeToString(SubtitleCues(cues, isComplete)))
                }
            }
            val dispatcher = Dispatchers.Default.limitedParallelism(1)
            val scope = CoroutineScope(dispatcher + Job())
            val delays = MediaDelays(InMemoryDataStore(), "DELAYS")
            fixture = Fixture(PlayerTracks(StreamApiClient(core), scope, delays), loaded, remembered)
            try {
                withContext(dispatcher) { withTimeout(20.seconds) { fixture.block() } }
            } finally {
                scope.cancel()
                core.scope.cancel()
            }
        }

        test("the subtitles of the server are shown and kept in the next session") {
            withTracks {
                begin(source)
                tracks.choice shouldBe null
                tracks.state.value.hasChoice shouldBe true
                loaded.receive() shouldBe ("one" to 300_000)
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("one true")

                tracks.end()
                begin(source)
                currentCues() shouldBe listOf("one true")
                loaded.tryReceive().isFailure shouldBe true

                tracks.reset()
                currentCues() shouldBe emptyList()
                tracks.state.value shouldBe PlayerTracks.State()
            }
        }

        test("what the user chooses is loaded, remembered and wins over the server") {
            withTracks {
                begin(source)
                loaded.receive()
                tracks.chooseSubtitles("two") shouldBe false
                remembered.receive() shouldBe TrackChoice(subtitleTrack = "two")
                loaded.receive().first shouldBe "two"
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("two true")

                tracks.chooseAudio(0) shouldBe false
                tracks.chooseAudio(1) shouldBe true
                tracks.choice shouldBe TrackChoice(1, "two")
                tracks.end()
                // Too late for the request of the next session.
                tracks.chooseSubtitles(null)
                begin(source.copy(audioTrack = 1, subtitleTrack = "two"))
                remembered.receive() shouldBe TrackChoice(1, TrackChoice.NO_SUBTITLES)
                tracks.state.value.run { audioTrack to subtitleTrack } shouldBe (1 to null)
                currentCues() shouldBe emptyList()
            }
        }

        test("a part of the subtitles is shown while the server reads the rest") {
            withTracks {
                incompleteAnswers = 1
                begin(source)
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("one false")
                // Soon after seeking, else only once in a while.
                loaded.receive() shouldBe ("one" to 300_000)
                withTimeoutOrNull(4.seconds) { loaded.receive() } shouldBe null
                position = 1.hours
                loaded.receive() shouldBe ("one" to 3_600_000)
                while (currentCues() != listOf("one true")) delay(10.milliseconds)
            }
        }

        test("subtitles that can't be loaded can be chosen again") {
            withTracks {
                incompleteAnswers = -1
                begin(source)
                awaitStatus(SubtitleStatus.FAILED)
                incompleteAnswers = 0
                tracks.chooseSubtitles("one")
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("one true")
            }
        }

        test("image subtitles need a new session, which has no cues") {
            withTracks {
                begin(source)
                loaded.receive()
                awaitStatus(SubtitleStatus.READY)
                tracks.chooseSubtitles("image") shouldBe true
                tracks.choice shouldBe TrackChoice(subtitleTrack = "image")
                tracks.state.value.run { subtitleTrack to subtitleStatus } shouldBe ("image" to SubtitleStatus.LOADING)
                currentCues() shouldBe emptyList()
                tracks.chooseSubtitles("image") shouldBe false

                tracks.end()
                begin(burnedSource)
                tracks.state.value.run { subtitleTrack to subtitleStatus } shouldBe ("image" to SubtitleStatus.READY)
                currentCues() shouldBe emptyList()
                tracks.chooseAudio(1) shouldBe true
                tracks.choice shouldBe TrackChoice(1, "image")
                tracks.end()
                begin(burnedSource.copy(audioTrack = 1))
                tracks.state.value.subtitleTrack shouldBe "image"

                tracks.chooseSubtitles("two") shouldBe true
                tracks.end()
                loaded.tryReceive().isFailure shouldBe true
                begin(source.copy(audioTrack = 1, subtitleTrack = "two"))
                loaded.receive().first shouldBe "two"
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("two true")
                tracks.chooseSubtitles(null) shouldBe false
                // The server remembers what new sessions ask for.
                remembered.receive() shouldBe TrackChoice(1, TrackChoice.NO_SUBTITLES)
            }
        }

        test("image subtitles chosen by the server are removed by a new session") {
            withTracks {
                begin(burnedSource)
                tracks.choice shouldBe null
                tracks.state.value.subtitleTrack shouldBe "image"
                tracks.chooseSubtitles(null) shouldBe true
                tracks.choice shouldBe TrackChoice(subtitleTrack = TrackChoice.NO_SUBTITLES)
                tracks.state.value.run { subtitleTrack to subtitleStatus } shouldBe (null to SubtitleStatus.READY)
            }
        }

        test("subtitles chosen before the session has started need another one") {
            withTracks {
                begin(source)
                tracks.chooseAudio(1)
                tracks.end()
                // The server could draw an image for the other audio.
                tracks.chooseSubtitles(null) shouldBe true
            }
        }

        test("image subtitles that weren't drawn are not shown as active") {
            withTracks {
                begin(source)
                tracks.chooseAudio(1)
                tracks.chooseSubtitles("image") shouldBe true
                tracks.end()
                begin(source.copy(audioTrack = 1))
                tracks.state.value.subtitleTrack shouldBe "one"
                tracks.choice shouldBe TrackChoice(audioTrack = 1)
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("one true")

                tracks.reset()
                begin(source.copy(subtitleTrack = "image", canBurnSubtitles = false))
                tracks.state.value.subtitleTrack shouldBe null
                tracks.chooseSubtitles("image") shouldBe false
                tracks.choice shouldBe null
                tracks.state.value.subtitleTrack shouldBe null
                tracks.state.value.missingSubtitlesNote shouldBe "Image-based subtitles aren't supported yet"
                begin(source.copy(canBurnSubtitles = false, limits = PlaybackLimits(allowsEncoding = false)))
                tracks.state.value.missingSubtitlesNote shouldBe "Image-based subtitles aren't available for your account"
                remembered.tryReceive().isFailure shouldBe true
            }
        }

        test("an image replaces chosen subtitles that no longer exist and can be removed") {
            withTracks {
                begin(source)
                tracks.chooseSubtitles("two") shouldBe false
                tracks.end()
                begin(burnedSource.copy(subtitleTracks = source.subtitleTracks.filter { it.id != "two" }))
                tracks.state.value.subtitleTrack shouldBe "image"
                tracks.choice shouldBe TrackChoice()
                tracks.chooseSubtitles(null) shouldBe true
            }
        }

        test("image subtitles can be chosen again or removed after an error") {
            withTracks {
                begin(burnedSource)
                tracks.fail()
                tracks.state.value.subtitleStatus shouldBe SubtitleStatus.FAILED
                tracks.chooseSubtitles("image") shouldBe true
                tracks.state.value.subtitleStatus shouldBe SubtitleStatus.LOADING
                tracks.fail()
                tracks.chooseSubtitles("one") shouldBe true
                begin(source)
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("one true")
            }
        }

        test("cues change between the positions of the player") {
            withTracks {
                begin(source)
                awaitStatus(SubtitleStatus.READY)
                tracks
                    .visibleCues(MutableStateFlow(900.milliseconds), MutableStateFlow(true), MutableStateFlow(1f))
                    .take(2)
                    .toList()
                    .map { it.size } shouldBe listOf(0, 1)
                val paused = tracks.visibleCues(MutableStateFlow(900.milliseconds), MutableStateFlow(false), MutableStateFlow(1f))
                withTimeoutOrNull(500.milliseconds) { paused.first { it.isNotEmpty() } } shouldBe null
            }
        }

        test("subtitles can be shown later or earlier, which is remembered for the file") {
            withTracks {
                // From 1 s to 2 s in the file, while the player is at 1 s.
                begin(source)
                awaitStatus(SubtitleStatus.READY)
                tracks.delaySubtitles(100.milliseconds)
                currentCues() shouldBe emptyList()
                tracks.delaySubtitles((-900).milliseconds)
                currentCues() shouldBe listOf("one true")
                tracks.delaySubtitles((-1).seconds)
                currentCues() shouldBe emptyList()

                tracks.reset()
                tracks.state.value.subtitleDelay shouldBe ZERO
                tracks.begin(MediaLinkId("other"), "token", source) { position }
                tracks.state.value.subtitleDelay shouldBe ZERO
                tracks.reset()
                begin(source)
                tracks.state.value.subtitleDelay shouldBe (-1).seconds

                tracks.delaySubtitles(1.hours)
                tracks.state.value.subtitleDelay shouldBe MAX_DELAY
            }
        }

        test("cues change at the delayed time between the positions of the player") {
            withTracks {
                begin(source)
                awaitStatus(SubtitleStatus.READY)
                tracks.delaySubtitles(10.seconds)
                tracks
                    .visibleCues(MutableStateFlow(10_900.milliseconds), MutableStateFlow(true), MutableStateFlow(1f))
                    .take(2)
                    .toList()
                    .map { it.size } shouldBe listOf(0, 1)
            }
        }

        test("a part of delayed subtitles is loaded for the time in the file") {
            withTracks {
                begin(source)
                loaded.receive()
                tracks.delaySubtitles(20.seconds)
                tracks.chooseSubtitles("two")
                loaded.receive() shouldBe ("two" to 280_000)
            }
        }

        test("cues follow the speed between the reported positions") {
            withTracks {
                begin(source)
                awaitStatus(SubtitleStatus.READY)

                // Behind the next position at the normal speed, which would show it then.
                suspend fun awaitCue(speed: Float) =
                    measureTime {
                        tracks
                            .visibleCues(MutableStateFlow(400.milliseconds), MutableStateFlow(true), MutableStateFlow(speed))
                            .first { it.isNotEmpty() }
                    }
                // Without a limit, as a busy computer can be late.
                (awaitCue(speed = 2f) >= 290.milliseconds) shouldBe true
                withTimeoutOrNull(700.milliseconds) { awaitCue(speed = 1f) } shouldBe null
            }
        }

        test("subtitles that were added are shown at once, unless another session has started since") {
            withTracks {
                tracks.addSubtitles(track("early"), null) shouldBe true
                begin(source.copy(subtitleTracks = source.subtitleTracks + track("early")))
                loaded.receive().first shouldBe "early"

                tracks.addSubtitles(track("new"), "token") shouldBe false
                loaded.receive().first shouldBe "new"
                awaitStatus(SubtitleStatus.READY)
                currentCues() shouldBe listOf("new true")
                tracks.addSubtitles(track("new"), "token") shouldBe false
                tracks.state.value.subtitles
                    .count { it.id == "new" } shouldBe 1

                tracks.addSubtitles(track("late"), "previous") shouldBe true
                tracks.choice shouldBe TrackChoice(subtitleTrack = "late")
                begin(source.copy(subtitleTracks = source.subtitleTracks + track("new") + track("late")))
                loaded.receive().first shouldBe "late"
                // The new session brings its own address.
                tracks.addSubtitles(track("new"), "previous") shouldBe false
                loaded.receive().first shouldBe "new"
            }
        }
    })
