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
package anystream.ui.video

import androidx.lifecycle.ViewModelStore
import anystream.client.SkipMode
import anystream.client.api.ChannelStep
import anystream.models.MediaLinkId
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.PlayNext
import anystream.presentation.player.SleepTime
import anystream.presentation.player.StillWatching
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

internal const val TV_CHANNEL = "library-1"
private const val MIDNIGHT = 1_800_000_000_000
private val HOUR = 1.hours.inWholeMilliseconds

/** One program begins every hour, and it was tuned while [position] was live. */
internal fun tvPlayback(
    number: Int,
    file: String = "$number",
    position: Duration = ZERO,
    channel: String = TV_CHANNEL,
): TvPlayback {
    val start = MIDNIGHT + number * HOUR
    return TvPlayback(
        channel = TvChannel(channel, "Cinema", number = "8", actions = setOf("watch", "live")),
        airing = TvAiring("$channel:$start:$number", channel, start, start + HOUR, "Program $number", actions = setOf("watch", "restart")),
        now = start + position.inWholeMilliseconds,
        position = position.inWholeMilliseconds,
        file = MediaLinkId(file),
    )
}

internal class FakeChannels : ChannelSource {
    /** Everything that was asked for. The player adds to it on its own thread. */
    val requests = CopyOnWriteArrayList<String>()
    var time = tvPlayback(1).now

    /** What [follow] and [live] tell. */
    val steps = Channel<ChannelStep>(Channel.UNLIMITED)
    var findAdjacent: suspend (steps: Int) -> TvPlayback? = { null }

    override fun now() = time

    private fun answer(request: String): Flow<ChannelStep> =
        flow {
            requests += request
            for (step in steps) {
                emit(step)
                if (step is ChannelStep.Play || step is ChannelStep.Closed) return@flow
            }
        }

    override fun follow(
        current: TvPlayback,
        staysBehind: Boolean,
    ) = answer("follow ${current.airing.title}" + if (staysBehind) " behind" else "")

    override fun live(channelId: String) = answer("live $channelId")

    override suspend fun adjacent(
        channelId: String,
        steps: Int,
    ): TvPlayback? {
        requests += "$channelId $steps"
        return findAdjacent(steps)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelPlayerTest :
    FunSpec({
        // Like in the app, everything uses the model on the same thread.
        val mainThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        beforeSpec { Dispatchers.setMain(mainThread) }
        afterSpec {
            Dispatchers.resetMain()
            mainThread.close()
        }

        class Fixture {
            val player = StubPlayerHandle()
            val channels = FakeChannels()
            val time = TestTimeSource()
            var closes = 0
            var isOpen = true

            /** What the navigation was told. */
            val tuned = CopyOnWriteArrayList<String>()
            private val store = ViewModelStore()
            val model = PlayerViewModel(
                playerHandle = player,
                loadMedia = {
                    flowOf(PlayedMedia(episodes = AdjacentEpisodes(next = PlayNext(MediaLinkId("episode"), "Next episode"))))
                },
                findArtworkUrl = { null },
                stillWatching = StillWatching(time),
                channels = channels,
            ).also {
                store.put("player", it)
                it.onClose = { closes++ }
            }
            val channel = checkNotNull(model.channel).also {
                it.onTune = { playback ->
                    if (isOpen) tuned += playback.airing.title
                    isOpen
                }
            }

            fun end() {
                player.stateFlow.value = PlayerHandle.State.ENDED
            }

            suspend fun playNext(number: Int) {
                end()
                channels.steps.send(ChannelStep.Play(tvPlayback(number)))
                waitUntil { tuned.lastOrNull() == "Program $number" }
            }

            fun clear() = store.clear()
        }

        suspend fun withChannel(
            first: TvPlayback = tvPlayback(1),
            block: suspend Fixture.() -> Unit,
        ) = withContext(mainThread) {
            Fixture().run {
                try {
                    channel.watch(first)
                    withTimeout(10.seconds) { block() }
                } finally {
                    clear()
                }
            }
        }

        test("one program follows the other in the same player, also in the background") {
            withChannel {
                model.sleepTimer.choose(SleepTime.MINUTES_60)
                player.setSpeed(1.25f)
                player.isInBackground.value = true
                playNext(2)
                // The navigation comes later.
                channel.watch(tvPlayback(2))
                playNext(3)
                player.calls shouldBe listOf("load 1", "load 2", "load 3")
                channels.requests shouldBe listOf("follow Program 1", "follow Program 2")
                model.sleepTimer.state.value
                    ?.time shouldBe SleepTime.MINUTES_60
                player.speedFlow.value shouldBe 1.25f
                player.isDisposed shouldBe false
                model.media.episodes shouldBe AdjacentEpisodes()
            }
        }

        test("a break is explained, and watching the end again cancels it") {
            withChannel {
                end()
                val next = tvPlayback(3).airing
                channels.steps.send(ChannelStep.Wait(13.minutes, next))
                waitUntil { channel.notice == ChannelNotice.Waiting(next.start, next) }
                channel.isWaiting shouldBe true
                closes shouldBe 0
                player.stateFlow.value = PlayerHandle.State.READY
                waitUntil { channel.notice == null }
                channel.isWaiting shouldBe false
                channels.steps.send(ChannelStep.Play(tvPlayback(3)))
                delay(200.milliseconds)
                player.calls shouldBe listOf("load 1")
            }
        }

        test("the first wait ends with a program, others can be a break, and short ones aren't shown") {
            withChannel {
                end()
                channels.steps.send(ChannelStep.Wait(1.minutes, null))
                waitUntil { channel.notice == ChannelNotice.Waiting(channels.time + 60_000, null) }
                channels.steps.send(ChannelStep.Wait(1.minutes, null))
                waitUntil { channel.notice == ChannelNotice.Waiting(null, null) }
                channels.steps.send(ChannelStep.Reconnect)
                waitUntil { channel.notice == ChannelNotice.Reconnecting }
                channels.steps.send(ChannelStep.Wait(1.seconds, null))
                waitUntil { channel.notice == null }
            }
        }

        test("nobody seems to watch after several programs, and the channel goes on once somebody does") {
            withChannel {
                (2..4).forEach { playNext(it) }
                time += 2.hours
                end()
                waitUntil { channel.isAsking }
                // The screen can turn off.
                channel.isWaiting shouldBe false
                player.playWhenReadyFlow.value shouldBe true
                channels.requests.last() shouldBe "follow Program 3"

                channel.goLive()
                channels.steps.send(ChannelStep.Play(tvPlayback(7)))
                waitUntil { tuned.last() == "Program 7" }
                channel.isAsking shouldBe false
                playNext(8)
            }
        }

        test("the sleep timer for the end stops the channel") {
            withChannel {
                model.sleepTimer.choose(SleepTime.END)
                end()
                waitUntil { !player.playWhenReadyFlow.value }
                channel.onHidden()
                channel.onVisible()
                delay(200.milliseconds)
                channels.requests shouldBe emptyList()
                closes shouldBe 0
            }
        }

        test("presses add up to one change, and in both directions") {
            withChannel {
                channels.findAdjacent = { tvPlayback(1, file = "other", channel = "library-$it") }
                repeat(3) { channel.switch(1) }
                channel.switch(-1)
                channel.notice shouldBe ChannelNotice.Switching(2)
                player.calls shouldBe listOf("load 1")
                waitUntil { player.calls.last() == "load other" }
                channels.requests shouldBe listOf("$TV_CHANNEL 2")
                channel.playback?.channel?.id shouldBe "library-2"
                channel.notice.shouldBeNull()

                channel.switch(1)
                channel.switch(-1)
                delay(600.milliseconds)
                channels.requests shouldBe listOf("$TV_CHANNEL 2")
            }
        }

        test("a channel that can't be changed is told, and the program goes on") {
            withChannel {
                channels.findAdjacent = { error("No connection") }
                channel.switch(1)
                waitUntil { channel.notice == ChannelNotice.Message(CHANNEL_CHANGE_FAILED) }
                channels.findAdjacent = { null }
                channel.switch(1)
                waitUntil { channel.notice == ChannelNotice.Message(NO_OTHER_CHANNELS) }
                player.calls shouldBe listOf("load 1")
                channel.playback shouldBe tvPlayback(1)
            }
        }

        test("a channel that has just gone off air is left out") {
            withChannel {
                channels.findAdjacent = { steps ->
                    val found = tvPlayback(1, channel = "library-$steps")
                    if (steps == -2) found else found.copy(file = null)
                }
                channel.switch(-1)
                waitUntil { channel.playback?.channel?.id == "library--2" }
            }
        }

        test("an answer after the user has left plays nothing") {
            withChannel {
                channels.findAdjacent = { tvPlayback(1, channel = "other") }
                channel.switch(1)
                isOpen = false
                waitUntil { channels.requests.isNotEmpty() }
                delay(200.milliseconds)
                player.calls shouldBe listOf("load 1")

                isOpen = true
                channel.goLive()
                channel.stop()
                channels.steps.send(ChannelStep.Play(tvPlayback(2)))
                end()
                delay(200.milliseconds)
                player.calls shouldBe listOf("load 1")
            }
        }

        test("a program that can't be played doesn't stop the channel, unless the user is behind") {
            withChannel {
                player.stateFlow.value = PlayerHandle.State.ERROR
                channels.steps.send(ChannelStep.Play(tvPlayback(2)))
                waitUntil { tuned == listOf("Program 2") }
            }
            withChannel {
                // It can take a while until an error is reported.
                channels.time = tvPlayback(2).now + 10_000
                player.stateFlow.value = PlayerHandle.State.ERROR
                waitUntil { channels.requests == listOf("follow Program 1") }
            }
            withChannel(tvPlayback(1).copy(now = tvPlayback(1).now + 20.minutes.inWholeMilliseconds)) {
                channels.time = tvPlayback(2).now + 10_000
                player.stateFlow.value = PlayerHandle.State.ERROR
                delay(200.milliseconds)
                channel.onHidden()
                channel.onVisible()
                delay(200.milliseconds)
                channels.requests shouldBe emptyList()
            }
        }

        test("only who has chosen to be behind what is live stays there") {
            suspend fun Fixture.follows(request: String) {
                end()
                waitUntil { channels.requests == listOf(request) }
            }
            // The start took its time.
            withChannel {
                channels.time = tvPlayback(2).now + 60_000
                follows("follow Program 1")
            }
            withChannel {
                player.pause()
                delay(100.milliseconds)
                player.play()
                follows("follow Program 1 behind")
            }
            withChannel {
                player.isInterruptedFlow.value = true
                delay(100.milliseconds)
                follows("follow Program 1 behind")
            }
            withChannel {
                delay(100.milliseconds)
                channels.time += 30.minutes.inWholeMilliseconds
                channel.startOver()
                delay(100.milliseconds)
                follows("follow Program 1 behind")
            }
            withChannel {
                player.pause()
                delay(100.milliseconds)
                player.play()
                channels.time += 30.minutes.inWholeMilliseconds
                channel.goLive()
                channels.steps.send(ChannelStep.Play(tvPlayback(1, position = 30.minutes)))
                waitUntil { player.seeks == listOf(30.minutes) }
                delay(100.milliseconds)
                end()
                waitUntil { channels.requests.last() == "follow Program 1" }
            }
        }

        test("a file that is still opening is loaded again at what is live") {
            withChannel {
                player.durationFlow.value = ZERO
                channel.goLive()
                channels.steps.send(ChannelStep.Play(tvPlayback(1, position = 30.minutes)))
                waitUntil { player.calls == listOf("load 1", "load 1") }
                channel.playback?.position shouldBe 30.minutes.inWholeMilliseconds
                player.seeks shouldBe emptyList()
            }
        }

        test("starting over works more than once, without another session") {
            withChannel {
                repeat(2) {
                    player.seekTo(20.minutes)
                    channel.startOver()
                    player.progressFlow.value shouldBe ZERO
                }
                player.calls shouldBe listOf("load 1")
            }
        }

        test("the same program is only moved to what is live") {
            withChannel {
                channel.goLive()
                channels.steps.send(ChannelStep.Play(tvPlayback(1, position = 30.minutes)))
                waitUntil { player.seeks == listOf(30.minutes) }
                player.calls shouldBe listOf("load 1")
            }
        }

        test("a channel that was paused for leaving the app during a break goes on afterwards") {
            withChannel {
                end()
                waitUntil { channels.requests.size == 1 }
                channel.onHidden()
                player.pause()
                delay(200.milliseconds)
                channels.steps.send(ChannelStep.Play(tvPlayback(2)))
                delay(200.milliseconds)
                player.calls shouldBe listOf("load 1")

                channel.onVisible()
                waitUntil { tuned == listOf("Program 2") }
                channels.requests.last() shouldBe "live $TV_CHANNEL"
            }
        }

        test("nothing starts while the app can't be seen or heard") {
            withChannel {
                channel.onHidden()
                end()
                delay(200.milliseconds)
                channels.requests shouldBe emptyList()
                player.isInPictureInPicture.value = true
                waitUntil { channels.requests == listOf("follow Program 1") }
            }
            // A minimized window is heard.
            withChannel {
                player.playsWhileHidden = true
                channel.onHidden()
                end()
                waitUntil { channels.requests == listOf("follow Program 1") }
            }
        }

        test("a program that was chosen long ago continues with what is live") {
            withContext(mainThread) {
                Fixture().run {
                    channels.time = tvPlayback(5).now
                    channel.watch(tvPlayback(1))
                    channels.steps.send(ChannelStep.Play(tvPlayback(5)))
                    waitUntil { player.calls == listOf("load 5") }
                    clear()
                }
            }
        }

        test("another player continues at the same position") {
            withContext(mainThread) {
                Fixture().run {
                    channel.watch(tvPlayback(1), HandoverPosition(MediaLinkId("1"), 5.minutes, isPlaying = false))
                    waitUntil { !player.playWhenReadyFlow.value }
                    player.progressFlow.value shouldBe 5.minutes
                    clear()
                }
            }
        }

        test("a channel that is gone is told before the player closes") {
            withChannel {
                end()
                channels.steps.send(ChannelStep.Closed)
                waitUntil { channel.notice == ChannelNotice.Message(CHANNEL_CLOSED) }
                closes shouldBe 0
                withTimeout(8.seconds) { while (closes == 0) delay(50.milliseconds) }
            }
        }

        test("intros are only skipped by themselves when something follows at once") {
            val live = tvPlayback(1, position = 10.minutes)
            SkipMode.AUTOMATIC.on(live) shouldBe SkipMode.BUTTON
            SkipMode.AUTOMATIC.on(live.copy(now = live.airing.end)) shouldBe SkipMode.AUTOMATIC
            SkipMode.AUTOMATIC.on(null) shouldBe SkipMode.AUTOMATIC
            SkipMode.OFF.on(live) shouldBe SkipMode.OFF
        }
    })

private suspend fun waitUntil(condition: () -> Boolean) =
    withTimeout(5.seconds) {
        while (!condition()) delay(10.milliseconds)
    }
