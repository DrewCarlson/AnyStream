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
package anystream.ui.video

import androidx.lifecycle.ViewModelStore
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.UpNext
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.SleepTime
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private fun episode(number: Int) =
    UpNext(
        episode = Episode(
            id = MetadataId("$number"),
            showId = MetadataId("show"),
            seasonId = MetadataId("season"),
            name = "Episode $number",
            tmdbId = number,
            overview = "",
            airDate = null,
            number = number,
            seasonNumber = 1,
            tmdbRating = null,
        ),
        mediaLinkId = MediaLinkId("$number"),
    )

class PlayerViewModelTest :
    FunSpec({
        class Fixture {
            val player = StubPlayerHandle()
            val opened = mutableListOf<String>()

            /** For the episodes of what is played. */
            var canLoad = CompletableDeferred(Unit)
            private val store = ViewModelStore()
            val model = PlayerViewModel(
                playerHandle = player,
                loadMedia = { id ->
                    flow {
                        canLoad.await()
                        val number = id.value.toInt()
                        emit(PlayedMedia(episodes = AdjacentEpisodes(episode(number - 1), episode(number + 1))))
                    }
                },
                findArtworkUrl = { null },
            ).also {
                store.put("player", it)
                it.onPlayEpisode = { id -> opened += id.value }
            }

            suspend fun start(isInBackground: Boolean) {
                model.load(MediaLinkId("1"))
                awaitEpisodes()
                player.isInBackground.value = isInBackground
            }

            suspend fun awaitEpisodes() = waitUntil { model.media != PlayedMedia() }

            fun end() {
                player.stateFlow.value = PlayerHandle.State.ENDED
            }

            fun clear() = store.clear()
        }

        suspend fun withModel(
            isInBackground: Boolean = true,
            block: suspend Fixture.() -> Unit,
        ) = Fixture().run {
            try {
                start(isInBackground)
                withTimeout(10.seconds) { block() }
            } finally {
                clear()
            }
        }

        test("the next episode starts at once while nobody sees the player") {
            withModel {
                end()
                waitUntil { opened == listOf("2") }
                player.calls shouldBe listOf("load 1", "load 2")
                // The navigation comes later.
                model.load(MediaLinkId("2"))
                awaitEpisodes()
                end()
                waitUntil { opened == listOf("2", "3") }
                delay(200.milliseconds)
                player.calls shouldBe listOf("load 1", "load 2", "load 3")
            }
        }

        test("the next episode starts when it becomes known after the end") {
            withModel {
                canLoad = CompletableDeferred()
                model.playEpisode(MediaLinkId("5"))
                end()
                delay(200.milliseconds)
                opened shouldBe listOf("5")
                canLoad.complete(Unit)
                waitUntil { opened == listOf("5", "6") }
            }
        }

        test("the user decides while the player can be seen, but not when leaving the app then") {
            withModel(isInBackground = false) {
                end()
                delay(200.milliseconds)
                opened shouldBe emptyList()
                player.isInBackground.value = true
                waitUntil { opened == listOf("2") }
            }
        }

        test("nothing starts by itself after a pause or when the user didn't want it") {
            withModel {
                player.pause()
                end()
                delay(200.milliseconds)
                opened shouldBe emptyList()
            }
            withModel {
                model.nextOffer.dismiss()
                end()
                delay(200.milliseconds)
                opened shouldBe emptyList()
                // Only for this episode.
                model.playEpisode(MediaLinkId("2"))
                awaitEpisodes()
                end()
                waitUntil { opened == listOf("2", "3") }
            }
        }

        test("the sleep timer for the end is kept until something ends, and nothing follows") {
            withModel {
                model.sleepTimer.choose(SleepTime.END)
                model.playEpisode(MediaLinkId("2"))
                awaitEpisodes()
                model.sleepTimer.state.value
                    ?.time shouldBe SleepTime.END
                end()
                player.playWhenReadyFlow.first { !it }
                model.sleepTimer.state.first { it == null }
                delay(200.milliseconds)
                opened shouldBe listOf("2")
            }
        }

        test("the timer pauses at once when it is set at the end") {
            withModel(isInBackground = false) {
                end()
                model.sleepTimer.choose(SleepTime.END)
                player.playWhenReadyFlow.first { !it }
                model.sleepTimer.state.first { it == null }
            }
        }
    })

private suspend fun waitUntil(condition: () -> Boolean) =
    withTimeout(5.seconds) {
        while (!condition()) delay(10.milliseconds)
    }
