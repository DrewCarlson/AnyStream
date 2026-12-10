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
package anystream.util

import anystream.libs.toVjsSource
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PlaybackCheckTest {
    private val source = PlaybackSource("url", "video/mp4", PlaybackMethod.DIRECT)

    private fun PlaybackCheck.play(
        seconds: IntRange,
        isVisible: Boolean = true,
        hasPicture: Boolean = true,
        hasSound: Boolean = true,
    ): Boolean? = seconds.map { update(it.seconds, isVisible, hasPicture, hasSound) }.last()

    @Test
    fun confirmsAfterTwoSeconds() {
        val check = PlaybackCheck(source)
        assertEquals(null, check.play(600..601))
        assertEquals(true, check.play(602..602))
    }

    /** Browsers report the progress only once per second then. */
    @Test
    fun confirmsAtTwiceTheSpeedInTheBackground() {
        val check = PlaybackCheck(source)
        check.play(0..0, isVisible = false)
        assertEquals(true, check.play(2..2, isVisible = false))
    }

    @Test
    fun failsWithoutPictureOrSound() {
        assertEquals(false, PlaybackCheck(source).play(0..2, hasPicture = false))
        assertEquals(false, PlaybackCheck(source).play(0..2, hasSound = false))
    }

    @Test
    fun ignoresTracksThatDoNotExist() {
        assertEquals(true, PlaybackCheck(source.copy(hasVideo = false)).play(0..2, hasPicture = false))
        assertEquals(true, PlaybackCheck(source.copy(hasAudio = false)).play(0..2, hasSound = false))
    }

    @Test
    fun ignoresPausesAndSeeks() {
        val check = PlaybackCheck(source)
        repeat(100) { assertEquals(null, check.play(5..5, hasSound = false)) }
        assertEquals(null, check.update(10.minutes, isVisible = true, hasPicture = true, hasSound = false))
        assertEquals(null, check.play(5..6, hasSound = false))
    }

    @Test
    fun waitsForThePictureInTheBackground() {
        val check = PlaybackCheck(source)
        assertEquals(null, check.play(0..100, isVisible = false, hasPicture = false))
        assertEquals(null, check.play(101..101, hasPicture = false))
        assertEquals(true, check.play(102..102))
    }

    @Test
    fun confirmsInTheBackground() {
        assertEquals(true, PlaybackCheck(source).play(0..2, isVisible = false))
    }

    @Test
    fun labelsSourcesLikeTheDetection() {
        fun typeOf(
            mimeType: String,
            method: PlaybackMethod?,
        ) = PlaybackSource("url", mimeType, method).toVjsSource().type

        assertEquals("video/mp4", typeOf("video/quicktime", PlaybackMethod.DIRECT))
        assertEquals("video/x-matroska", typeOf("video/x-matroska", PlaybackMethod.DIRECT))
        assertEquals("application/x-mpegURL", typeOf("application/vnd.apple.mpegURL", PlaybackMethod.HLS_COPY))
        assertEquals("application/x-mpegURL", typeOf("application/vnd.apple.mpegURL", null))
        assertEquals("application/dash+xml", typeOf("application/dash+xml", PlaybackMethod.HLS_COPY))
    }
}
