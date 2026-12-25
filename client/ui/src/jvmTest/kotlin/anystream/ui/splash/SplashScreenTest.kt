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
package anystream.ui.splash

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import anystream.ui.video.keyEvent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

private const val WIDTH = 400
private const val HEIGHT = 800
private const val FRAME = 16
private val BACKGROUND = Color(0xFF0B0C0F).toArgb()
private val APP = Color.Green.toArgb()

class SplashScreenTest :
    FunSpec({
        class Fixture(
            isPlayed: Boolean = true,
            isStarted: Boolean = true,
        ) : AutoCloseable {
            var isStarted by mutableStateOf(isStarted)
            var isPlayed by mutableStateOf(isPlayed)
            var clicks = 0
            private var millis = 0L
            private val scene = ImageComposeScene(WIDTH, HEIGHT, coroutineContext = Dispatchers.Unconfined) {
                SplashScreen(isPlayed = this.isPlayed, isStarted = this.isStarted) {
                    Box(Modifier.fillMaxSize().background(Color.Green).clickable(interactionSource = null, indication = null) { clicks++ })
                }
            }

            /** The color at the place after some time. */
            fun play(
                time: Int = 0,
                name: String? = null,
                x: Int = WIDTH / 2,
                y: Int = HEIGHT / 2,
            ): Int {
                repeat(time / FRAME) {
                    millis += FRAME
                    scene.render(millis * 1_000_000).close()
                }
                return scene.render(millis * 1_000_000).use { image ->
                    System.getenv("SPLASH_FRAMES")?.takeIf { name != null }?.let {
                        File(it, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    }
                    Bitmap.makeFromImage(image).use { it.getColor(x, y) }
                }
            }

            fun tap() {
                val center = Offset(WIDTH / 2f, HEIGHT / 2f)
                scene.sendPointerEvent(PointerEventType.Press, center)
                scene.sendPointerEvent(PointerEventType.Release, center)
            }

            fun press(key: Key) {
                scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(keyEvent(key, KeyEventType.KeyUp))
                play(FRAME)
            }

            override fun close() = scene.close()
        }

        test("the app opens from the center after the logo has unfolded") {
            Fixture().use { splash ->
                // The triangle of the play button is a hole, and its circle is white.
                splash.play() shouldBe BACKGROUND
                splash.play(x = WIDTH / 2 - 40) shouldBe Color.White.toArgb()
                splash.play(y = HEIGHT / 2 - 60) shouldBe BACKGROUND
                listOf(192, 400, 640, 960, 1200, 1500).fold(0) { last, time ->
                    splash.play(time - last, "splash-$time") shouldBe BACKGROUND
                    time
                }
                // The logo is there now.
                splash.play(y = HEIGHT / 2 - 100) shouldBe Color.White.toArgb()
                splash.play(480, "splash-1980") shouldBe APP
                splash.play(x = 0, y = 0) shouldBe BACKGROUND
                splash.play(400) shouldBe APP
                splash.play(x = 0, y = 0) shouldBe APP
                splash.tap()
                splash.clicks shouldBe 1
            }
        }

        test("nothing moves below the launch screen of the system") {
            Fixture(isStarted = false).use { splash ->
                splash.play(5000) shouldBe BACKGROUND
                splash.play(x = WIDTH / 2 - 40) shouldBe Color.White.toArgb()
                splash.isStarted = true
                splash.play(2400) shouldBe APP
            }
        }

        test("a tap opens the app right away and does nothing in it") {
            Fixture().use { splash ->
                splash.play(200) shouldBe BACKGROUND
                splash.tap()
                splash.play(640) shouldBe APP
                splash.play(x = 0, y = 0) shouldBe APP
                splash.clicks shouldBe 0
            }
        }

        test("a key opens the app right away and does nothing in it") {
            Fixture().use { splash ->
                splash.play(200) shouldBe BACKGROUND
                splash.press(Key.Tab)
                splash.press(Key.Enter)
                splash.play(640) shouldBe APP
                splash.clicks shouldBe 0
                splash.press(Key.Tab)
                splash.press(Key.Enter)
                splash.clicks shouldBe 1
            }
        }

        test("a link that arrives later opens the app right away") {
            Fixture().use { splash ->
                splash.play(200) shouldBe BACKGROUND
                splash.isPlayed = false
                splash.play(640) shouldBe APP
                splash.play(x = 0, y = 0) shouldBe APP
            }
        }

        test("the app is there at once without the animation") {
            Fixture(isPlayed = false).use { it.play() shouldBe APP }
        }
    })
