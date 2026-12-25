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
package anystream.client

import anystream.models.PlaybackSource
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class AutomaticQualityTest :
    FunSpec({
        val hd = VideoQuality(720, 3_000_000)

        test("it is only offered when the server can do it") {
            val source = PlaybackSource(url = "url", mimeType = "type", quality = hd)
            source.automaticQuality shouldBe null
            source.copy(canAdaptQuality = true).automaticQuality shouldBe AutomaticQuality(isOn = false, ceiling = hd)
            source.copy(canAdaptQuality = true, adaptsQuality = true).automaticQuality?.isOn shouldBe true
        }

        test("the picture that is shown is named by its usual size") {
            fun detail(
                width: Int,
                height: Int,
            ) = AutomaticQuality(isOn = true).showing(width, height).detail
            detail(1280, 720) shouldBe "Now 720p"
            detail(1280, 536) shouldBe "Now 720p"
            detail(720, 1280) shouldBe "Now 720p"
            detail(1440, 1080) shouldBe "Now 1080p"
            detail(852, 356) shouldBe "Now 480p"
            detail(3840, 1600) shouldBe "Now 4K"
            detail(1024, 576) shouldBe "Now 576p"
            detail(0, 0) shouldBe "Adapts to your connection"
        }

        test("the maximum of the device is shown") {
            AutomaticQuality(isOn = false, hd).detail shouldBe "Adapts to your connection, up to 720p · 3 Mbps"
            AutomaticQuality(isOn = true, hd).showing(640, 360).detail shouldBe "Now 360p, up to 720p · 3 Mbps"
            // Only what is played counts.
            AutomaticQuality(isOn = false, height = 720).detail shouldBe "Adapts to your connection"
        }
    })
