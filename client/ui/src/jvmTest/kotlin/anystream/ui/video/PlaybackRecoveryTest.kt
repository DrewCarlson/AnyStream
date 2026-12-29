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
package anystream.ui.video

import anystream.client.api.PlaybackFailure
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Clock
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PlaybackRecoveryTest :
    FunSpec({
        var now = Instant.fromEpochSeconds(0)
        val clock = object : Clock {
            override fun now() = now
        }

        beforeTest { now = Instant.fromEpochSeconds(0) }

        test("a lost connection is awaited for ten minutes, less and less often") {
            val recovery = PlaybackRecovery(clock)
            val delays = generateSequence { recovery.next(PlaybackFailure.CONNECTION, ZERO)?.also { now += it } }.toList()
            delays.take(5) shouldContainExactly listOf(2, 5, 10, 15, 15).map { it.seconds }
            (now - Instant.fromEpochSeconds(0) >= 10.minutes) shouldBe true
            (now - Instant.fromEpochSeconds(0) < 11.minutes) shouldBe true
        }

        test("only playing again starts the time anew") {
            val recovery = PlaybackRecovery(clock)
            recovery.next(PlaybackFailure.CONNECTION, ZERO) shouldBe 2.seconds
            recovery.isWaiting shouldBe true
            recovery.onConnected()
            recovery.isWaiting shouldBe false
            now += 11.minutes
            // The server answers, but nothing was heard.
            recovery.next(PlaybackFailure.CONNECTION, ZERO) shouldBe null
            recovery.onPlaying()
            recovery.next(PlaybackFailure.CONNECTION, ZERO) shouldBe 2.seconds
        }

        test("a broken file is tried once at every place, and a refusal never") {
            val recovery = PlaybackRecovery(clock)
            recovery.next(PlaybackFailure.MEDIA, 5.minutes) shouldNotBe null
            recovery.next(PlaybackFailure.MEDIA, 5.minutes + 3.seconds) shouldBe null
            recovery.next(PlaybackFailure.MEDIA, 6.minutes) shouldNotBe null
            recovery.next(PlaybackFailure.REFUSED, 8.minutes) shouldBe null
        }
    })
