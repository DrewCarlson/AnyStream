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

import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.ViewModelStore
import anystream.client.together.PlayerReading
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.media.MediaCardModel
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.PlayNext
import anystream.presentation.player.SleepTime
import anystream.presentation.player.StillWatching
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private fun episode(number: Int) = PlayNext(MediaLinkId("$number"), "S1 E$number · Episode $number")

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest :
    FunSpec({
        // Like in the app, everything uses the model on the same thread.
        val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        beforeSpec { Dispatchers.setMain(mainThread) }
        afterSpec {
            Dispatchers.resetMain()
            mainThread.close()
        }

        class Fixture(
            reloadEpisodes: (suspend (MediaLinkId, PlayedMedia) -> AdjacentEpisodes)?,
            private val lastEpisode: Int,
        ) {
            val player = StubPlayerHandle()

            /** The model adds to it on its own thread. */
            val opened = CopyOnWriteArrayList<String>()

            val time = TestTimeSource()
            var sleeps = 0
            var closes = 0
            var isBonusFile = false

            /** For the episodes of what is played. */
            var canLoad = CompletableDeferred(Unit)
            private val store = ViewModelStore()
            val model = PlayerViewModel(
                playerHandle = player,
                loadMedia = { id ->
                    flow {
                        canLoad.await()
                        val number = id.value.toInt()
                        val next = if (number < lastEpisode) episode(number + 1) else null
                        emit(PlayedMedia(episodes = AdjacentEpisodes(episode(number - 1), next), isBonusFile = isBonusFile))
                    }
                },
                findArtworkUrl = { null },
                findContinueWatching = { listOf(MediaCardModel(MetadataId("other"), "Other")) },
                reloadEpisodes = reloadEpisodes,
                stillWatching = StillWatching(time),
                onSleep = { sleeps++ },
            ).also {
                store.put("player", it)
                it.onPlayEpisode = { id -> opened += id.value }
                it.onClose = { closes++ }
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

            /** Three episodes have followed without any input. */
            suspend fun leaveAlone() {
                repeat(3) {
                    model.startNextEpisode(MediaLinkId("${it + 2}"))
                    awaitEpisodes()
                }
                time += 2.hours
            }

            fun clear() = store.clear()
        }

        suspend fun withModel(
            isInBackground: Boolean = true,
            reloadEpisodes: (suspend (MediaLinkId, PlayedMedia) -> AdjacentEpisodes)? = null,
            lastEpisode: Int = 100,
            block: suspend Fixture.() -> Unit,
        ) = withContext(mainThread) {
            Fixture(reloadEpisodes, lastEpisode).run {
                try {
                    start(isInBackground)
                    withTimeout(10.seconds) { block() }
                } finally {
                    clear()
                }
            }
        }

        test("a paused video stays paused when another player continues") {
            withModel {
                model.load(PLAYED_LINK, handover = HandoverPosition(PLAYED_LINK, 5.minutes, isPlaying = false))
                waitUntil { !player.playWhenReadyFlow.value }
                player.progressFlow.value shouldBe 5.minutes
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

        test("a scene starts at its position, what follows doesn't") {
            withModel(isInBackground = false) {
                model.load(MediaLinkId("2"), startAt = 5.minutes)
                player.progressFlow.value shouldBe 5.minutes
                model.playEpisode(MediaLinkId("3"))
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

        test("the player closes once at the end when nothing follows") {
            listOf(false, true).forEach { isInBackground ->
                withModel(isInBackground, lastEpisode = 2) {
                    end()
                    delay(200.milliseconds)
                    closes shouldBe 0
                    model.playEpisode(MediaLinkId("2"))
                    awaitEpisodes()
                    player.stateFlow.value = PlayerHandle.State.READY
                    delay(100.milliseconds)
                    end()
                    waitUntil { closes == 1 }
                    player.isInPictureInPicture.value = true
                    delay(200.milliseconds)
                    closes shouldBe 1
                }
            }
        }

        test("the player closes at the end of a trailer, and when the user didn't want what follows") {
            withModel(isInBackground = false) {
                model.nextOffer.dismiss()
                end()
                waitUntil { closes == 1 }
            }
            withModel(isInBackground = false) {
                end()
                delay(200.milliseconds)
                closes shouldBe 0
                model.nextOffer.dismiss()
                Snapshot.sendApplyNotifications()
                waitUntil { closes == 1 }
            }
            withModel(isInBackground = false) {
                isBonusFile = true
                model.playEpisode(MediaLinkId("2"))
                awaitEpisodes()
                end()
                waitUntil { closes == 1 }
            }
        }

        test("the player stays open while it isn't known what follows, and when a paused video is moved to its end") {
            withModel(isInBackground = false, lastEpisode = 5) {
                canLoad = CompletableDeferred()
                model.playEpisode(MediaLinkId("5"))
                end()
                delay(200.milliseconds)
                closes shouldBe 0
                canLoad.complete(Unit)
                waitUntil { closes == 1 }
            }
            withModel(isInBackground = false, lastEpisode = 1) {
                player.pause()
                end()
                delay(200.milliseconds)
                closes shouldBe 0
            }
        }

        test("the player closes when the sleep timer ends with the last episode") {
            withModel(isInBackground = false, lastEpisode = 1) {
                model.sleepTimer.choose(SleepTime.END)
                end()
                waitUntil { closes == 1 }
                sleeps shouldBe 1
            }
        }

        test("a playlist that got another title goes on, one that ends closes the player") {
            withModel(isInBackground = false, lastEpisode = 1, reloadEpisodes = { _, _ -> AdjacentEpisodes(next = episode(7)) }) {
                end()
                waitUntil { model.media.episodes.next == episode(7) }
                delay(200.milliseconds)
                closes shouldBe 0
            }
            withModel(isInBackground = false, lastEpisode = 1, reloadEpisodes = { _, _ -> AdjacentEpisodes() }) {
                end()
                waitUntil { closes == 1 }
            }
        }

        test("a playlist that was changed in the background goes on as it is now") {
            withModel(reloadEpisodes = { id, _ -> AdjacentEpisodes(next = episode(id.value.toInt() + 5)) }) {
                end()
                waitUntil { opened == listOf("6") }
                awaitEpisodes()
                end()
                waitUntil { opened == listOf("6", "11") }
            }
            withModel(reloadEpisodes = { _, _ -> AdjacentEpisodes() }) {
                end()
                waitUntil { model.media == PlayedMedia() }
                delay(200.milliseconds)
                opened shouldBe emptyList()
            }
        }

        test("a playlist is loaded again when its next title is offered, and at the end") {
            var last = 3
            withModel(isInBackground = false, reloadEpisodes = { _, media ->
                media.episodes.copy(next = episode(last))
            }) {
                model.media.episodes.next shouldBe episode(2)
                model.nextOffer.update(position = 39.9.minutes, duration = 40.minutes, hasEnded = false)
                Snapshot.sendApplyNotifications()
                waitUntil { model.media.episodes.next == episode(3) }
                last = 4
                end()
                waitUntil { model.media.episodes.next == episode(4) }
                opened shouldBe emptyList()
            }
        }

        test("what can be continued is loaded when it is shown, and again for the next title") {
            withModel(isInBackground = false) {
                model.continueWatching shouldBe emptyList()
                model.nextOffer.update(position = 37.minutes, duration = 40.minutes, hasEnded = false)
                Snapshot.sendApplyNotifications()
                waitUntil { model.continueWatching.size == 1 }
                model.load(MediaLinkId("2"))
                model.continueWatching shouldBe emptyList()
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

        test("another device does what the user could do here") {
            withModel {
                val remote = model.asConnectedPlayer()
                remote.pause()
                remote.seekByUser(20.minutes)
                player.seeks shouldBe listOf(20.minutes)
                remote.read() shouldBe PlayerReading(20.minutes, 40.minutes, isPlaying = false, isReady = true)
                remote.selectAudio(1)
                remote.selectSubtitles(null)
                player.calls shouldBe listOf("load 1", "audio 1", "subtitles null")
                remote.stop()
                closes shouldBe 1
            }
        }

        test("the player only pauses in the background when nobody seems to listen, and playing goes on with the next episode") {
            withModel {
                leaveAlone()
                end()
                player.playWhenReadyFlow.first { !it }
                delay(200.milliseconds)
                opened shouldBe listOf("2", "3", "4")
                sleeps shouldBe 1
                // It is still there when the user comes back.
                model.nextOffer.isAsking shouldBe true

                player.play()
                waitUntil { opened.last() == "5" }
                awaitEpisodes()
                end()
                waitUntil { opened.last() == "6" }
            }
        }

        test("a player in a small window pauses instead of asking") {
            withModel(isInBackground = false) {
                player.isInPictureInPicture.value = true
                leaveAlone()
                end()
                player.playWhenReadyFlow.first { !it }
                model.nextOffer.isAsking shouldBe true
            }
        }

        test("a visible player asks without pausing, and doesn't after any input") {
            withModel(isInBackground = false) {
                leaveAlone()
                end()
                waitUntil { model.nextOffer.isAsking }
                player.playWhenReadyFlow.value shouldBe true
                sleeps shouldBe 0
            }
            withModel(isInBackground = false) {
                leaveAlone()
                player.pause()
                delay(100.milliseconds)
                player.play()
                end()
                delay(200.milliseconds)
                model.nextOffer.isAsking shouldBe false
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
