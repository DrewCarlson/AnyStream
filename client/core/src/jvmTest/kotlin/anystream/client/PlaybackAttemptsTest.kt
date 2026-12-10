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

import anystream.models.AudioMode
import anystream.models.DASH_MIME_TYPE
import anystream.models.PlaybackMethod
import anystream.models.PlaybackMethod.DIRECT
import anystream.models.PlaybackMethod.HLS_COPY
import anystream.models.PlaybackMethod.HLS_FULL
import anystream.models.PlaybackMethod.HLS_PARTIAL
import anystream.models.PlaybackSource
import anystream.models.StreamFormat
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PlaybackAttemptsTest :
    FunSpec({
        val start = 10.minutes

        fun PlaybackAttempts.begin(method: PlaybackMethod?) = begin(PlaybackSource("url", "video/mp4", method), start)

        test("every method is tried until none is left") {
            val attempts = PlaybackAttempts()
            attempts.failedMethod shouldBe null
            attempts.begin(DIRECT) shouldBe true
            attempts.next(ZERO) shouldBe start
            attempts.failedMethod shouldBe DIRECT
            attempts.begin(HLS_COPY) shouldBe true
            attempts.next(ZERO) shouldBe start
            attempts.failedMethod shouldBe HLS_COPY
            attempts.begin(HLS_FULL) shouldBe true
            attempts.hasNext shouldBe false
            attempts.next(ZERO) shouldBe null
        }

        test("HLS is tried after DASH, before another method") {
            fun PlaybackAttempts.beginDash() = begin(PlaybackSource("url", DASH_MIME_TYPE, HLS_FULL), start)
            val attempts = PlaybackAttempts()
            attempts.beginDash() shouldBe true
            attempts.streamFormat shouldBe null
            attempts.next(ZERO) shouldBe start
            attempts.streamFormat shouldBe StreamFormat.HLS
            attempts.failedMethod shouldBe null
            attempts.forNewAudio().streamFormat shouldBe StreamFormat.HLS
            attempts.forNewVideo().streamFormat shouldBe StreamFormat.HLS

            attempts.begin(HLS_COPY) shouldBe true
            attempts.next(ZERO) shouldBe start
            attempts.failedMethod shouldBe HLS_COPY
            // The server ignored what was asked for.
            attempts.beginDash() shouldBe false
        }

        test("a position chosen by the user is kept when nothing played") {
            val attempts = PlaybackAttempts()
            attempts.begin(DIRECT)
            attempts.seekTo(30.minutes)
            attempts.next(ZERO) shouldBe 30.minutes
        }

        test("there are at most three attempts") {
            val attempts = PlaybackAttempts()
            listOf(DIRECT, HLS_COPY).forEach { method ->
                attempts.begin(method)
                attempts.next(ZERO) shouldBe start
            }
            attempts.begin(HLS_PARTIAL) shouldBe true
            attempts.next(ZERO) shouldBe null
        }

        test("a server that chooses the failed method again or an unknown one ends playback") {
            listOf(HLS_COPY to false, DIRECT to false, null to false, HLS_PARTIAL to true).forEach { (method, expected) ->
                val attempts = PlaybackAttempts()
                attempts.begin(HLS_COPY)
                attempts.next(ZERO)
                attempts.begin(method) shouldBe expected
            }
        }

        test("a server that doesn't send a method can't choose another one") {
            val attempts = PlaybackAttempts()
            attempts.begin(null) shouldBe true
            attempts.confirm()
            attempts.next(1.hours) shouldBe null
        }

        test("a player that fails before its stream was opened ends playback") {
            val attempts = PlaybackAttempts()
            attempts.next(ZERO) shouldBe null
            attempts.begin(DIRECT)
            attempts.next(ZERO)
            attempts.next(ZERO) shouldBe null
            attempts.failedMethod shouldBe DIRECT
        }

        test("what played before is tried again once, continuing where it failed") {
            val attempts = PlaybackAttempts()
            attempts.begin(DIRECT)
            attempts.confirm()
            attempts.next(20.minutes) shouldBe 20.minutes
            attempts.failedMethod shouldBe null

            attempts.begin(DIRECT) shouldBe true
            attempts.confirm()
            attempts.next(30.minutes) shouldBe 30.minutes
            attempts.failedMethod shouldBe DIRECT

            // The new stream isn't confirmed by the previous one.
            attempts.begin(HLS_COPY) shouldBe true
            attempts.next(ZERO) shouldBe start
            attempts.failedMethod shouldBe HLS_COPY
        }

        test("only failures of the original count for another quality") {
            val attempts = PlaybackAttempts()
            attempts.begin(DIRECT)
            attempts.next(ZERO)
            attempts.forNewVideo().failedMethod shouldBe DIRECT

            val reduced = attempts.forNewVideo()
            reduced.begin(PlaybackSource("url", "video/mp4", HLS_PARTIAL, quality = VideoQuality(720, 3_000_000)), start)
            reduced.next(ZERO)
            reduced.failedMethod shouldBe HLS_PARTIAL
            reduced.forNewAudio().failedMethod shouldBe HLS_PARTIAL
            reduced.forNewAudio().forNewVideo().failedMethod shouldBe DIRECT
        }

        test("what fails with a subtitle in the video says nothing about the original") {
            val attempts = PlaybackAttempts()
            attempts.begin(PlaybackSource("url", "video/mp4", HLS_PARTIAL, burnedSubtitle = "stream-3"), start)
            attempts.next(ZERO)
            attempts.failedMethod shouldBe HLS_PARTIAL
            attempts.forNewVideo().failedMethod shouldBe null
        }

        test("what fails with automatic quality says nothing about the original") {
            val attempts = PlaybackAttempts()
            attempts.begin(PlaybackSource("url", "video/mp4", HLS_PARTIAL, adaptsQuality = true), start)
            attempts.next(ZERO)
            attempts.failedMethod shouldBe HLS_PARTIAL
            attempts.forNewVideo().failedMethod shouldBe null
        }

        test("what fails in night mode says nothing about the original") {
            val attempts = PlaybackAttempts()
            attempts.begin(PlaybackSource("url", "video/mp4", HLS_PARTIAL, audioMode = AudioMode.NIGHT), start)
            attempts.next(ZERO)
            attempts.failedMethod shouldBe HLS_PARTIAL
            attempts.forNewVideo().failedMethod shouldBe null
        }

        test("an original file has to start within 20 seconds of wanting to play").config(coroutineTestScope = true) {
            val attempts = PlaybackAttempts()
            val wantsToPlay = MutableStateFlow(true)
            attempts.begin(DIRECT)
            var hasTimedOut = false
            val timeout = launch {
                attempts.awaitStartTimeout(wantsToPlay)
                hasTimedOut = true
            }
            delay(15.seconds)
            wantsToPlay.value = false
            delay(1.hours)
            hasTimedOut shouldBe false
            wantsToPlay.value = true
            delay(19.seconds)
            hasTimedOut shouldBe false
            delay(2.seconds)
            hasTimedOut shouldBe true
            timeout.join()
        }

        test("what was confirmed without a picture is checked again").config(coroutineTestScope = true) {
            val attempts = PlaybackAttempts()
            attempts.begin(DIRECT)
            val timeout = launch { attempts.awaitStartTimeout(MutableStateFlow(true)) }
            delay(10.seconds)
            attempts.confirm()
            delay(1.hours)
            attempts.checkAgain(30.minutes)
            delay(19.seconds)
            attempts.isConfirmed shouldBe false
            timeout.isActive shouldBe true
            delay(2.seconds)
            timeout.isActive shouldBe false
            // The user has missed what played since.
            attempts.next(31.minutes) shouldBe 30.minutes
            attempts.failedMethod shouldBe DIRECT
        }

        test("a check that isn't needed keeps the start position") {
            val attempts = PlaybackAttempts()
            attempts.begin(DIRECT)
            attempts.checkAgain(30.minutes)
            attempts.next(ZERO) shouldBe start
        }

        test("confirmed files and HLS have no start timeout").config(coroutineTestScope = true) {
            listOf(DIRECT, HLS_COPY).forEach { method ->
                val attempts = PlaybackAttempts()
                attempts.begin(method)
                val timeout = launch { attempts.awaitStartTimeout(MutableStateFlow(true)) }
                delay(10.seconds)
                if (method == DIRECT) attempts.confirm()
                delay(1.hours)
                timeout.isActive shouldBe true
                timeout.cancel()
            }
        }
    })
