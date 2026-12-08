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
package anystream.presentation.music

import anystream.models.LoudnessMode
import anystream.models.MetadataId
import anystream.models.TrackLoudness
import anystream.models.api.MusicTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class CrossfadeTest :
    FunSpec({
        fun song(
            id: String,
            album: String = id,
            duration: Duration = 3.minutes,
        ) = track(id).copy(albumId = MetadataId(album), duration = duration)

        fun crossfade(
            first: MusicTrack,
            second: MusicTrack,
            isShuffled: Boolean = false,
        ): Duration {
            val queue = MusicQueue.of(listOf(first, second)).withShuffle(isShuffled)
            return queue.findCrossfade(checkNotNull(queue.next), 6.seconds)
        }

        test("the tracks of an album are never mixed, unless they are shuffled") {
            crossfade(song("a"), song("b")) shouldBe 6.seconds
            crossfade(song("a", "album"), song("b", "album")) shouldBe ZERO
            crossfade(song("a", "album"), song("b", "album"), isShuffled = true) shouldBe 6.seconds
        }

        test("short tracks are still heard alone") {
            crossfade(song("a", duration = 9.seconds), song("b")) shouldBe 3.seconds
            crossfade(song("a"), song("b", duration = 6.seconds)) shouldBe 2.seconds
            crossfade(song("a"), song("b", duration = ZERO)) shouldBe ZERO
        }

        test("both tracks together stay equally loud") {
            val time = TestTimeSource()
            val volumes = mutableListOf<Pair<Float, Float>>()
            runTest {
                fade(1.seconds, time) { outgoing, incoming ->
                    volumes += outgoing to incoming
                    time += 250.milliseconds
                }
            }
            volumes.size shouldBe 5
            volumes.first() shouldBe (1f to 0f)
            volumes.last() shouldBe (0f to 1f)
            volumes.forEach { (outgoing, incoming) -> outgoing * outgoing + incoming * incoming shouldBe (1f plusOrMinus 0.001f) }

            volumes.clear()
            runTest { fade(ZERO, time) { outgoing, incoming -> volumes += outgoing to incoming } }
            volumes shouldBe listOf(0f to 1f)
        }

        test("tracks are only made quieter, and enough for their loudest moment") {
            infix fun Float.shouldBeAbout(expected: Float) = this shouldBe (expected plusOrMinus 0.001f)
            val loud = TrackLoudness(trackGain = -6.0, trackPeak = 1.0, albumGain = -12.0, albumPeak = 1.0)
            LoudnessMode.TRACK.volumeOf(loud) shouldBeAbout 0.501f
            LoudnessMode.ALBUM.volumeOf(loud) shouldBeAbout 0.251f
            LoudnessMode.OFF.volumeOf(loud) shouldBe 1f
            LoudnessMode.TRACK.volumeOf(null) shouldBe 1f
            LoudnessMode.TRACK.volumeOf(TrackLoudness()) shouldBe 1f
            LoudnessMode.ALBUM.volumeOf(TrackLoudness(trackGain = -6.0)) shouldBeAbout 0.501f
            LoudnessMode.TRACK.volumeOf(TrackLoudness(trackGain = 9.0, trackPeak = 0.2)) shouldBe 1f
            LoudnessMode.TRACK.volumeOf(TrackLoudness(trackGain = -1.0, trackPeak = 1.25)) shouldBeAbout 0.8f
        }
    })
