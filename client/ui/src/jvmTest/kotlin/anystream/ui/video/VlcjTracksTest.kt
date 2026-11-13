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

import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

private val DIRECT = PlaybackSource("/video.mkv", "video/x-matroska", PlaybackMethod.DIRECT)
private val PLAYING = VlcjTracks(
    hasLength = true,
    isVideoSelected = true,
    isAudioSelected = true,
    displayedPictures = 1,
    decodedAudio = 1,
)

class VlcjTracksTest :
    FunSpec({
        test("pictures and sound confirm playback") {
            PLAYING.playAsExpected(DIRECT, 0.seconds) shouldBe true
        }

        test("only expected tracks are needed") {
            val noVideo = PLAYING.copy(isVideoSelected = false, displayedPictures = 0)
            val noAudio = PLAYING.copy(isAudioSelected = false, decodedAudio = 0)
            noVideo.playAsExpected(DIRECT.copy(hasVideo = false), 0.seconds) shouldBe true
            noAudio.playAsExpected(DIRECT.copy(hasAudio = false), 0.seconds) shouldBe true
        }

        test("tracks without a decoder are unplayable") {
            listOf(
                PLAYING.copy(isVideoSelected = false, displayedPictures = 0),
                PLAYING.copy(isAudioSelected = false, decodedAudio = 0),
            ).forEach {
                it.playAsExpected(DIRECT, 1.seconds) shouldBe null
                it.playAsExpected(DIRECT, 2.seconds) shouldBe false
            }
        }

        test("selected tracks get more time to show or decode something") {
            listOf(PLAYING.copy(displayedPictures = 0), PLAYING.copy(decodedAudio = 0)).forEach {
                it.playAsExpected(DIRECT, 9.seconds) shouldBe null
                it.playAsExpected(DIRECT, 10.seconds) shouldBe false
            }
        }

        test("original files without a length are unplayable") {
            val endless = PLAYING.copy(hasLength = false)
            endless.playAsExpected(DIRECT, 1.seconds) shouldBe null
            endless.playAsExpected(DIRECT, 2.seconds) shouldBe false
            endless.playAsExpected(DIRECT.copy(method = PlaybackMethod.HLS_COPY), 0.seconds) shouldBe true
        }

        test("the last method plays without sound but not without pictures") {
            val silent = PLAYING.copy(isAudioSelected = false, decodedAudio = 0)
            val black = PLAYING.copy(displayedPictures = 0)
            listOf(PlaybackMethod.HLS_FULL, null).forEach { method ->
                silent.playAsExpected(DIRECT.copy(method = method), 60.seconds) shouldBe null
                black.playAsExpected(DIRECT.copy(method = method), 60.seconds) shouldBe false
            }
        }
    })
