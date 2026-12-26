/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui

import androidx.compose.ui.geometry.Rect
import anystream.ui.components.QrScannerControls
import anystream.ui.components.QrScannerZoom
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private val time = TestTimeSource()

private fun zoom(max: Float = 10f) = QrScannerZoom(time).apply { start(0.5f..max) }

/** In the middle of the image. */
private fun code(size: Float) = Rect(0.5f - size / 2, 0.5f - size / 2, 0.5f + size / 2, 0.5f + size / 2)

private fun QrScannerZoom.advance(
    duration: Duration,
    code: Rect? = null,
) = repeat((duration / 100.milliseconds).toInt()) {
    time += 100.milliseconds
    if (code != null) onUnreadCode(code)
    update()
}

class QrScannerZoomTest :
    FunSpec({
        test("the zoom stays in the range of the camera and is limited") {
            zoom(max = 4f).run {
                pinch(20f)
                ratio shouldBe 4f
                pinch(0.01f)
                ratio shouldBe 1f
            }
            zoom(max = 100f).run {
                pinch(20f)
                ratio shouldBe 8f
            }
        }

        test("without a code the zoom goes up and back again") {
            val zoom = zoom()
            zoom.advance(1.9.seconds)
            zoom.ratio shouldBe 1f
            zoom.advance(100.milliseconds)
            zoom.ratio shouldBe 2f
            listOf(3f, 2f, 1f, 2f).forEach {
                zoom.advance(2.seconds)
                zoom.ratio shouldBe it
            }
        }

        test("a small code is enlarged once it couldn't be read for a while") {
            val zoom = zoom()
            zoom.advance(600.milliseconds, code(0.3f))
            zoom.ratio shouldBe 1f
            zoom.advance(100.milliseconds, code(0.3f))
            zoom.ratio shouldBe (0.5f / 0.3f plusOrMinus 0.01f)
        }

        test("a tiny code is enlarged in steps, up to a limit") {
            val zoom = zoom()
            zoom.advance(700.milliseconds, code(0.05f))
            zoom.ratio shouldBe 2f
            zoom.advance(700.milliseconds, code(0.1f))
            zoom.ratio shouldBe 4f
            zoom.advance(700.milliseconds, code(0.2f))
            zoom.ratio shouldBe 5f
        }

        test("a code at the edge stays in the image") {
            val zoom = zoom()
            zoom.advance(5.seconds, Rect(0.02f, 0.4f, 0.2f, 0.6f))
            zoom.ratio shouldBe 1f
        }

        test("a code that is large enough isn't enlarged, and the search goes on after it is gone") {
            val zoom = zoom()
            zoom.advance(5.seconds, code(0.6f))
            zoom.ratio shouldBe 1f
            zoom.advance(2.seconds)
            zoom.ratio shouldBe 1f
            zoom.advance(500.milliseconds)
            zoom.ratio shouldBe 2f
        }

        test("the search starts again without zoom after a code was lost") {
            val zoom = zoom()
            zoom.advance(700.milliseconds, code(0.05f))
            zoom.advance(2.seconds)
            zoom.ratio shouldBe 1f
        }

        test("nothing changes while codes are read") {
            val zoom = zoom()
            repeat(5) {
                zoom.advance(1.seconds)
                zoom.onCodeRead()
            }
            zoom.ratio shouldBe 1f
        }

        test("nothing changes automatically after the user has zoomed") {
            listOf<QrScannerZoom.() -> Unit>({ pinch(1.5f) }, { toggle() }).forEach { setZoom ->
                val zoom = zoom()
                zoom.setZoom()
                val ratio = zoom.ratio
                zoom.advance(5.seconds, code(0.05f))
                zoom.advance(5.seconds)
                zoom.ratio shouldBe ratio
                zoom.reset()
                zoom.advance(5.seconds)
                zoom.ratio shouldBe 1f
            }
        }

        test("two fingers that don't move change nothing") {
            val zoom = zoom()
            zoom.pinch(1f)
            zoom.advance(2.seconds)
            zoom.ratio shouldBe 2f
        }

        test("the button shows the zoom and changes it") {
            val zoom = zoom()
            ScreenFixture(isTelevision = false) { QrScannerControls(zoom, {}) }.use { screen ->
                screen.click("Zoom 1x")
                zoom.ratio shouldBe 2f
                zoom.pinch(1.2f)
                screen.advance(100.milliseconds)
                screen.click("Zoom 2.4x")
                screen.names shouldContain "Zoom 1x"
            }
        }

        test("cameras without zoom have no button") {
            ScreenFixture(isTelevision = false) { QrScannerControls(zoom(max = 1f), {}) }.use { screen ->
                screen.names shouldNotContain "Zoom 1x"
            }
        }
    })
