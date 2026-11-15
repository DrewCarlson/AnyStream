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
package anystream.service.stream.encoding

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeBetween
import io.kotest.matchers.shouldBe

class VideoQualityTest :
    FunSpec({
        test("qualities don't exceed the video") {
            availableQualities(1920, 800, "h264", 10_000_000).map { it.height to it.bitrate / 1_000 } shouldBe
                listOf(1080 to 8_000, 1080 to 5_000, 720 to 3_000, 480 to 1_500, 360 to 700)
            availableQualities(1440, 1080, "h264", null).first().height shouldBe 1080
            availableQualities(1080, 1920, "h264", null).first().height shouldBe 1080
            availableQualities(1280, 720, "h264", null).first().height shouldBe 720
            availableQualities(3840, 1600, "hevc", 15_000_000).first() shouldBe VideoQuality(2160, 20_000_000)
            availableQualities(320, 240, "h264", 300_000).shouldBeEmpty()
        }

        test("the default bitrate grows with size and frame rate") {
            defaultBitrate(1920, 1080, 24.0) shouldBe 8_000_000
            defaultBitrate(3840, 2160, 24.0).shouldBeBetween(20_000_000, 25_000_000)
            defaultBitrate(1920, 1080, 60.0).shouldBeBetween(12_000_000, 13_000_000)
            defaultBitrate(160, 90, null) shouldBe 500_000
        }
    })
