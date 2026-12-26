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
package anystream.ui.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import anystream.ui.theme.colors
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe

private const val SIZE = 1_000

/** A picture of colors and how much of it they cover. */
private fun picture(vararg shares: Pair<Color, Float>): IntArray =
    shares.flatMap { (color, share) -> List((SIZE * share).toInt()) { color.toArgb() } }.toIntArray()

class CoverColorsTest :
    FunSpec({
        test("texts can be read on the colors of every cover") {
            val steps = listOf(0, 64, 128, 192, 255)
            for (red in steps) {
                for (green in steps) {
                    for (blue in steps) {
                        val (background, accent) = coverColorsOf(picture(Color(red, green, blue) to 1f))
                        contrast(colors.onSurface, background) shouldBeGreaterThanOrEqual 4.5f
                        contrast(colors.onSurfaceVariant, background) shouldBeGreaterThanOrEqual 4.5f
                        contrast(colors.error, background) shouldBeGreaterThanOrEqual 4.5f
                        contrast(accent, background) shouldBeGreaterThanOrEqual 4.5f
                        // The icon of the play button.
                        contrast(accent, Color.Black) shouldBeGreaterThanOrEqual 4.5f
                    }
                }
            }
        }

        test("a colorful part wins over a larger gray one") {
            val blue = coverColorsOf(picture(Color.Gray to 0.7f, Color.Black to 0.1f, Color(30, 60, 200) to 0.2f))
            blue.background.blue shouldBeGreaterThan blue.background.red
            blue.accent.blue shouldBeGreaterThan blue.accent.red
            val gray = coverColorsOf(picture(Color.Gray to 0.98f, Color.Red to 0.02f))
            gray.accent.red shouldBe gray.accent.blue
        }

        test("a picture without visible pixels keeps the colors of the app") {
            coverColorsOf(picture(Color.Transparent to 1f)) shouldBe CoverColors.Default
            coverColorsOf(IntArray(0)) shouldBe CoverColors.Default
        }

        test("contrast is the same in both directions") {
            contrast(Color.Black, Color.White) shouldBe (21f plusOrMinus 0.01f)
            contrast(Color.White, Color.Black) shouldBe (21f plusOrMinus 0.01f)
            contrast(Color.Red, Color.Red) shouldBe 1f
        }
    })
