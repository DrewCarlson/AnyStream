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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NextEpisodeOfferTest :
    FunSpec({
        test("the next episode is offered in the last seconds") {
            fun isOffered(
                position: Duration,
                duration: Duration,
                hasEnded: Boolean = false,
            ) = NextEpisodeOffer().apply { update(position, duration, hasEnded) }.isVisible

            isOffered(39.minutes + 29.seconds, 40.minutes) shouldBe false
            isOffered(39.minutes + 30.seconds, 40.minutes) shouldBe true
            // The last 30 seconds would be too much of it.
            isOffered(4.minutes + 50.seconds, 5.minutes) shouldBe false
            isOffered(4.minutes + 51.seconds, 5.minutes) shouldBe true
            isOffered(ZERO, ZERO) shouldBe false
            // Some files are shorter than they claim.
            isOffered(39.minutes, 40.minutes, hasEnded = true) shouldBe true
        }

        test("a dismissed offer only returns after going back") {
            val offer = NextEpisodeOffer()
            offer.update(299.seconds, 300.seconds, hasEnded = false)
            offer.dismiss()
            offer.isVisible shouldBe false
            // Another audio track is loaded.
            offer.update(ZERO, ZERO, hasEnded = false)
            offer.update(300.seconds, 300.seconds, hasEnded = true)
            offer.isVisible shouldBe false

            offer.update(100.seconds, 300.seconds, hasEnded = false)
            offer.isVisible shouldBe false
            offer.update(299.seconds, 300.seconds, hasEnded = false)
            offer.isVisible shouldBe true
        }

        test("the next episode is offered during the credits") {
            val offer = NextEpisodeOffer()

            fun update(position: Duration) = offer.update(position, 40.minutes, hasEnded = false, creditsStart = 38.minutes)
            update(38.minutes - 1.seconds)
            offer.isVisible shouldBe false
            update(38.minutes)
            offer.isVisible shouldBe true
            offer.dismiss()
            // Also not a second time in the last seconds.
            update(40.minutes - 1.seconds)
            offer.isVisible shouldBe false
            update(37.minutes)
            update(38.minutes)
            offer.isVisible shouldBe true

            // The position isn't real while something is loading.
            val loading = NextEpisodeOffer()
            loading.update(39.minutes, ZERO, hasEnded = false, creditsStart = 38.minutes)
            loading.isVisible shouldBe false
        }

        test("it counts down 10 seconds, and starts over when it was interrupted") {
            runTest {
                val offer = NextEpisodeOffer()
                val interrupted = launch { offer.countDown() }
                runCurrent()
                offer.secondsLeft shouldBe 10
                advanceTimeBy(3.seconds)
                runCurrent()
                offer.secondsLeft shouldBe 7
                interrupted.cancel()
                runCurrent()
                offer.secondsLeft shouldBe null

                val start = currentTime
                offer.countDown()
                currentTime - start shouldBe 10_000
                offer.secondsLeft shouldBe null
            }
        }
    })
