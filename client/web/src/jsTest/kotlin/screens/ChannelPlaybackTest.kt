/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.screens

import anystream.FakeServer
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvGuide
import anystream.models.api.TvPlayback
import anystream.models.api.TvRow
import anystream.models.api.TvTune
import anystream.presentation.player.STILL_WATCHING
import anystream.settle
import anystream.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

private const val TUNE = "/api/live-tv/tune"
private const val NOW = 1_000_000_000L
private const val HOUR = 3_600_000L

class ChannelPlaybackTest {
    private val server = FakeServer()
    private val scope: CoroutineScope = MainScope()
    private val tuned = mutableListOf<Pair<TvPlayback, Boolean>>()
    private val messages = mutableListOf<String>()
    private var closings = 0

    private val channels = listOf("1", "2", "3", "4").map { TvChannel(it, "Channel $it", actions = setOf("watch")) }

    @AfterTest
    fun cleanUp() = scope.cancel()

    private fun playbackOf(
        channel: TvChannel = channels.first(),
        end: Long = NOW + HOUR,
        file: String? = "file",
        next: TvAiring? = null,
    ) = TvPlayback(
        channel = channel,
        airing = TvAiring("airing", channel.id, NOW - HOUR, end, "Title"),
        now = NOW,
        position = HOUR,
        file = file?.let(::MediaLinkId),
        next = next,
    )

    /** The client knows the time of the server afterwards. */
    private suspend fun play(playback: TvPlayback = playbackOf()): ChannelPlayback {
        server.bodies["/api/live-tv/guide"] = json.encodeToString(TvGuide(NOW, channels.map { TvRow(it) }))
        server.client.liveTv.guide()
        return ChannelPlayback(
            api = server.client.liveTv,
            scope = scope,
            playback = playback,
            startPosition = playback.position.milliseconds,
            onTune = { next, isAutomatic -> tuned += next to isAutomatic },
            onMessage = { messages += it },
            onClosed = { closings += 1 },
        )
    }

    private fun tunedIds() = server.changes.map { json.decodeFromString<TvTune>(it).channelId }

    @Test
    fun quickPressesAddUp() =
        runTest {
            val channel = play()
            server.results[TUNE] = json.encodeToString(playbackOf(channels[2]))
            repeat(3) { channel.switch(1) }
            channel.switch(-1)
            assertEquals("CH +2", channel.notice)
            waitUntil { tuned.isNotEmpty() }
            settle()
            assertEquals(listOf("3"), tunedIds())
            assertEquals(listOf(false), tuned.map { it.second })
        }

    @Test
    fun aFailedSwitchIsToldAndStartsFromThisChannelAgain() =
        runTest {
            val channel = play()
            server.failures["POST $TUNE"] = "Broken"
            channel.switch(1)
            waitUntil { messages.isNotEmpty() }
            assertEquals(listOf("Couldn't change the channel"), messages)
            assertEquals(null, channel.notice)

            server.failures.clear()
            server.results[TUNE] = json.encodeToString(playbackOf(channels[1]))
            channel.switch(1)
            waitUntil { tuned.isNotEmpty() }
            assertEquals(listOf("2", "2"), tunedIds())
        }

    @Test
    fun channelsWithoutAProgramAreLeftOut() =
        runTest {
            val channel = play()
            server.results[TUNE] = json.encodeToString(playbackOf(channels[1], file = null))
            // For the next request.
            server.beforeChange = { server.results[TUNE] = json.encodeToString(playbackOf(channels[2])) }
            channel.switch(1)
            waitUntil { tuned.isNotEmpty() }
            assertEquals(listOf("2", "3"), tunedIds())
            assertEquals(listOf("3"), tuned.map { it.first.channel.id })
            assertTrue(messages.isEmpty())
        }

    @Test
    fun tellsWhenNothingIsOnAnywhereElse() =
        runTest {
            val channel = play()
            server.results[TUNE] = json.encodeToString(playbackOf(channels[1], file = null))
            channel.switch(1)
            waitUntil { messages.isNotEmpty() }
            assertEquals(listOf("There are no other channels"), messages)
            assertTrue(tuned.isEmpty())
        }

    @Test
    fun theNextProgramFollowsByItself() =
        runTest {
            val channel = play(playbackOf(end = NOW))
            server.results[TUNE] = json.encodeToString(playbackOf(file = "next"))
            channel.onEnded(isUnsure = false, isAsleep = false)
            waitUntil { tuned.isNotEmpty() }
            assertEquals(listOf(MediaLinkId("next") to true), tuned.map { it.first.file to it.second })
        }

    @Test
    fun aBreakShowsWhatIsNextAndGoingBackEndsTheWait() =
        runTest {
            val channel = play(playbackOf(end = NOW))
            val next = TvAiring("next", "1", NOW + 2 * HOUR, NOW + 3 * HOUR, "Evening Movie")
            server.results[TUNE] = json.encodeToString(playbackOf(file = null, next = next))
            channel.onEnded(isUnsure = false, isAsleep = false)
            waitUntil { channel.notice != null }
            val notice = channel.notice.orEmpty()
            assertTrue(notice.startsWith("Next program at ") && notice.endsWith(" · Evening Movie"), notice)
            channel.cancel()
            settle()
            assertEquals(null, channel.notice)
            assertEquals(0, closings)
            assertTrue(tuned.isEmpty())
        }

    @Test
    fun aChannelThatIsGoneCloses() =
        runTest {
            val channel = play(playbackOf(end = NOW))
            server.unknown = setOf(TUNE)
            channel.onEnded(isUnsure = false, isAsleep = false)
            waitUntil { closings > 0 }
            assertEquals(1, closings)
        }

    @Test
    fun asksBeforeItGoesOnWhenNobodySeemsToWatch() =
        runTest {
            val channel = play(playbackOf(end = NOW))
            server.results[TUNE] = json.encodeToString(playbackOf(file = "next"))
            channel.onEnded(isUnsure = true, isAsleep = false)
            settle()
            assertTrue(channel.isAsking)
            assertEquals(STILL_WATCHING, channel.notice)
            assertEquals(listOf(KEEP_WATCHING), channel.pills(onKeepWatching = {}, onStartOver = {}).map { it.label })
            assertTrue(tuned.isEmpty())
            channel.goLive()
            waitUntil { tuned.isNotEmpty() }
            assertFalse(channel.isAsking)
            assertEquals(listOf(false), tuned.map { it.second })
        }

    @Test
    fun anErrorAfterTheEndGoesOnForWhoIsLive() =
        runTest {
            val channel = play(playbackOf(end = NOW - 1))
            server.results[TUNE] = json.encodeToString(playbackOf(file = "next"))
            channel.onFailed(isUnsure = false, isAsleep = false)
            waitUntil { tuned.isNotEmpty() }
            assertEquals(null, json.decodeFromString<TvTune>(server.changes.single()).at)
        }

    @Test
    fun whoHasPausedStaysBehindLive() =
        runTest {
            val channel = play(playbackOf(end = NOW - 1))
            server.results[TUNE] = json.encodeToString(playbackOf(file = "next"))
            channel.onPaused()
            channel.onEnded(isUnsure = false, isAsleep = false)
            waitUntil { tuned.isNotEmpty() }
            assertEquals(NOW - 1, json.decodeFromString<TvTune>(server.changes.single()).at)
        }

    @Test
    fun anErrorBehindLiveStaysVisible() =
        runTest {
            val channel = play(playbackOf(end = NOW - 1))
            server.results[TUNE] = json.encodeToString(playbackOf(file = "next"))
            channel.onPaused()
            channel.onFailed(isUnsure = false, isAsleep = false)
            settle()
            assertTrue(tuned.isEmpty())
            assertEquals(null, channel.notice)
        }
}
