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

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SeekBarTest :
    FunSpec({
        class Fixture {
            val seeks = mutableListOf<Float>()
            var scrubbed by mutableStateOf<Float?>(null)
            var backgroundTaps = 0
            private var time = 0L

            // The bar is at the bottom, from 152 to 200.
            val scene = ImageComposeScene(width = 400, height = 200) {
                Box(
                    contentAlignment = Alignment.BottomStart,
                    modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { backgroundTaps++ } },
                ) {
                    SeekBar(
                        progress = { 0.1f },
                        buffered = { 0.2f },
                        scrubbed = { scrubbed },
                        onScrub = { scrubbed = it },
                        onSeek = { seeks += it },
                    )
                }
            }

            fun send(
                type: PointerEventType,
                x: Float,
                y: Float,
            ) {
                time += 16
                scene.render(time * 1_000_000).close()
                scene.sendPointerEvent(type, Offset(x, y), timeMillis = time, type = PointerType.Touch)
                scene.render(time * 1_000_000).close()
            }
        }

        test("a tap next to the visible bar seeks and doesn't reach the player behind it") {
            val fixture = Fixture()
            try {
                fixture.send(PointerEventType.Press, x = 300f, y = 171f)
                fixture.scrubbed shouldBe 0.75f
                fixture.send(PointerEventType.Release, x = 300f, y = 171f)
            } finally {
                fixture.scene.close()
            }
            fixture.seeks.shouldContainExactly(0.75f)
            fixture.scrubbed shouldBe null
            fixture.backgroundTaps shouldBe 0
        }

        test("dragging seeks once, at the end, also when the finger leaves the bar") {
            val fixture = Fixture()
            try {
                fixture.send(PointerEventType.Press, x = 40f, y = 184f)
                fixture.send(PointerEventType.Move, x = 200f, y = 150f)
                fixture.scrubbed shouldBe 0.5f
                fixture.seeks.shouldBeEmpty()
                fixture.send(PointerEventType.Move, x = 900f, y = 100f)
                fixture.send(PointerEventType.Release, x = 900f, y = 100f)
            } finally {
                fixture.scene.close()
            }
            fixture.seeks.shouldContainExactly(1f)
            fixture.scrubbed shouldBe null
        }

        test("the preview is centered above the position, but stays within the bar") {
            previewStart(fraction = 0.5f, barWidth = 1000, previewWidth = 200) shouldBe 400
            previewStart(fraction = 0f, barWidth = 1000, previewWidth = 200) shouldBe 0
            previewStart(fraction = 0.95f, barWidth = 1000, previewWidth = 200) shouldBe 800
            previewStart(fraction = 1f, barWidth = 1000, previewWidth = 200) shouldBe 800
            previewStart(fraction = 1f, barWidth = 100, previewWidth = 200) shouldBe 0
        }

        test("a position is the second that was chosen") {
            listOf(40.minutes, 2.hours + 13.minutes, 5.hours).forEach { duration ->
                (0..duration.inWholeSeconds step 10).forEach { second ->
                    val position = second.seconds
                    duration.at((position / duration).toFloat()) shouldBe position
                }
            }
        }

        test("the last picture wins, and those that can't be read are left out") {
            val red = picture(Color.RED)
            val blue = picture(Color.BLUE)
            var fraction by mutableFloatStateOf(0f)
            val scene = ImageComposeScene(width = 400, height = 200) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                    SeekBar(
                        progress = { 0f },
                        buffered = { 0f },
                        scrubbed = { fraction },
                        onScrub = {},
                        onSeek = {},
                        duration = 100.minutes,
                        frameAt = {
                            when (it) {
                                ZERO -> red
                                50.minutes -> byteArrayOf(1, 2, 3)
                                else -> blue
                            }
                        },
                    )
                }
            }

            // Where the picture is for both ends of the bar.
            suspend fun awaitColor(
                x: Int,
                isExpected: (Int) -> Boolean,
            ) = withTimeout(10.seconds) {
                while (!isExpected(
                        scene
                            .render()
                            .use { it.toComposeImageBitmap().toPixelMap()[x, 100] }
                            .toArgb(),
                    )
                ) {
                    delay(10.milliseconds)
                }
            }
            try {
                awaitColor(x = 20) { Color(it).red > 200 && Color(it).blue < 50 }
                fraction = 0.5f
                awaitColor(x = 200) { Color(it).red < 50 && Color(it).blue < 50 }
                repeat(20) {
                    fraction = it / 20f
                    scene.render().close()
                }
                fraction = 1f
                awaitColor(x = 380) { Color(it).blue > 200 && Color(it).red < 50 }
            } finally {
                scene.close()
            }
        }
    })

private fun picture(color: Color): ByteArray {
    val image = BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB)
    image.createGraphics().run {
        this.color = color
        fillRect(0, 0, image.width, image.height)
        dispose()
    }
    return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
}
