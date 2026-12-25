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
package anystream.presentation.player

import anystream.client.SkipMode
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MediaMarkerType.CHAPTER
import anystream.models.MediaMarkerType.CREDITS
import anystream.models.MediaMarkerType.INTRO
import anystream.models.MediaMarkerType.RECAP
import anystream.models.findCreditsStart
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

class SkipOfferTest :
    FunSpec({
        fun marker(
            type: MediaMarkerType,
            start: Int,
            end: Int,
        ) = MediaMarker(type, start.seconds, end.seconds)

        fun SkipOffer.updateAt(
            position: Double,
            markers: List<MediaMarker>,
            areControlsVisible: Boolean = false,
            hasUpNext: Boolean = false,
            duration: Int = 1000,
        ): MediaMarkerType? {
            update(markers, position.seconds, duration.seconds, areControlsVisible, hasUpNext)
            return marker?.type
        }

        val intro = listOf(marker(CHAPTER, 100, 160), marker(INTRO, 100, 160), marker(CHAPTER, 160, 1000))

        test("an intro is offered for 10 seconds, and as long as the controls are visible") {
            val offer = SkipOffer()
            mapOf(99.9 to null, 100.0 to INTRO, 109.9 to INTRO, 110.0 to null, 150.0 to null, 160.0 to null).forEach { (position, type) ->
                withClue(position) { offer.updateAt(position, intro) shouldBe type }
            }
            val visible = SkipOffer()
            mapOf(99.9 to null, 100.0 to INTRO, 110.0 to INTRO, 155.0 to INTRO, 155.1 to null, 160.0 to null).forEach { (position, type) ->
                withClue(position) { visible.updateAt(position, intro, areControlsVisible = true) shouldBe type }
            }
            visible.marker shouldBe null
        }

        test("only the controls bring it back after going back") {
            // Skipped, watched and only its first seconds repeated.
            listOf(160.0, 170.0, 111.0).forEach { next ->
                val offer = SkipOffer()
                offer.updateAt(100.0, intro) shouldBe INTRO
                offer.updateAt(105.0, intro) shouldBe INTRO
                offer.updateAt(next, intro) shouldBe null
                offer.updateAt(101.0, intro) shouldBe null
                offer.updateAt(102.0, intro) shouldBe null
                offer.updateAt(102.0, intro, areControlsVisible = true) shouldBe INTRO
                offer.updateAt(103.0, intro) shouldBe null
            }
        }

        test("loading another track doesn't count as leaving it") {
            val offer = SkipOffer()
            offer.updateAt(101.0, intro) shouldBe INTRO
            offer.updateAt(0.0, emptyList(), duration = 0) shouldBe null
            offer.updateAt(102.0, intro) shouldBe INTRO
        }

        test("every part has its own offer, the later one wins when they overlap") {
            val markers = listOf(marker(RECAP, 0, 60), marker(INTRO, 50, 120))
            val offer = SkipOffer()
            offer.updateAt(0.0, markers) shouldBe RECAP
            offer.updateAt(20.0, markers) shouldBe null
            offer.updateAt(50.0, markers) shouldBe INTRO
            offer.updateAt(70.0, markers) shouldBe null
        }

        test("intros and recaps are skipped once by themselves when the user wants that") {
            val markers = listOf(marker(RECAP, 0, 40), marker(INTRO, 40, 100), marker(CREDITS, 900, 960))
            val offer = SkipOffer()

            fun skipAt(
                position: Int,
                areControlsVisible: Boolean = false,
            ) = offer.update(markers, position.seconds, 1000.seconds, areControlsVisible, false, SkipMode.AUTOMATIC)
            skipAt(0) shouldBe markers[0]
            offer.marker shouldBe null
            // The player needs a moment to get there.
            skipAt(1) shouldBe null
            offer.marker shouldBe null
            offer.skipped shouldBe null
            skipAt(40, areControlsVisible = true) shouldBe markers[1]
            offer.marker shouldBe null
            offer.skipped shouldBe markers[0]
            skipAt(100) shouldBe null
            offer.skipped shouldBe markers[1]
            skipAt(105) shouldBe null
            offer.skipped shouldBe null
            // The user wants to see it.
            skipAt(42) shouldBe null
            offer.marker shouldBe null
            skipAt(43, areControlsVisible = true) shouldBe null
            offer.marker shouldBe markers[1]
            skipAt(900) shouldBe null
            offer.marker shouldBe markers[2]
        }

        test("a position in the middle of an intro was chosen by the user") {
            val offer = SkipOffer()
            offer.update(intro, 130.seconds, 1000.seconds, false, false, SkipMode.AUTOMATIC) shouldBe null
        }

        test("it only tells about an intro that was really skipped") {
            val offer = SkipOffer()

            fun skippedAt(position: Int): MediaMarker? {
                offer.update(intro, position.seconds, 1000.seconds, false, false, SkipMode.AUTOMATIC)
                return offer.skipped
            }
            // The player still reports the old position.
            listOf(100, 100, 101).forEach { skippedAt(it) shouldBe null }
            skippedAt(160) shouldBe intro[1]
            skippedAt(103) shouldBe null
            // The user has watched it.
            listOf(158, 159, 161, 170, 160).forEach { withClue(it) { skippedAt(it) shouldBe null } }
        }

        test("nothing is skipped by itself up to the end of the video, as the next one would start") {
            val markers = listOf(marker(RECAP, 100, 1000))
            val offer = SkipOffer()
            offer.update(markers, 101.seconds, 1000.seconds, false, false, SkipMode.AUTOMATIC) shouldBe null
            offer.marker shouldBe markers.single()
        }

        test("nothing is offered when it is turned off") {
            val offer = SkipOffer()
            offer.update(intro, 101.seconds, 1000.seconds, true, false, SkipMode.OFF) shouldBe null
            offer.marker shouldBe null
        }

        test("chapters can't be skipped") {
            SkipOffer().updateAt(100.0, listOf(marker(CHAPTER, 100, 200)), areControlsVisible = true) shouldBe null
        }

        test("the next episode takes the place of final credits") {
            val final = listOf(marker(CREDITS, 900, 1000))
            SkipOffer().updateAt(901.0, final) shouldBe CREDITS
            SkipOffer().updateAt(901.0, final, areControlsVisible = true, hasUpNext = true) shouldBe null

            val followed = listOf(marker(CREDITS, 900, 960))
            SkipOffer().updateAt(901.0, followed, hasUpNext = true) shouldBe CREDITS
        }

        test("credits that are followed by most of a video are no reason to finish it") {
            listOf(marker(CREDITS, 900, 960), marker(CREDITS, 970, 1000)).findCreditsStart(1000.seconds) shouldBe 900.seconds
            // Two episodes in one file.
            listOf(marker(CREDITS, 480, 500), marker(CREDITS, 960, 1000)).findCreditsStart(1000.seconds) shouldBe 960.seconds
            listOf(marker(CREDITS, 10, 40)).findCreditsStart(1000.seconds) shouldBe null
            listOf(marker(CREDITS, 900, 1000)).findCreditsStart(0.seconds) shouldBe null
            intro.findCreditsStart(160.seconds) shouldBe null
        }

        test("nothing of the few seconds behind the credits is shown") {
            marker(CREDITS, 900, 995).skipTarget(1000.seconds) shouldBe 1000.seconds
            marker(CREDITS, 900, 960).skipTarget(1000.seconds) shouldBe 960.seconds
        }

        test("the end of the video limits what can be skipped") {
            val credits = listOf(marker(CREDITS, 900, 2000))
            SkipOffer().updateAt(995.0, credits, areControlsVisible = true) shouldBe CREDITS
            SkipOffer().updateAt(995.1, credits, areControlsVisible = true) shouldBe null
        }
    })
