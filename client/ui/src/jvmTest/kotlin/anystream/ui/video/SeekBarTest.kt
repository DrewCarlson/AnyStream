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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class SeekBarTest :
    FunSpec({
        class Fixture {
            val seeks = mutableListOf<Float>()
            var scrubbed by mutableStateOf<Float?>(null)
            var backgroundTaps = 0
            private var time = 0L

            // The bar is at the bottom, from 168 to 200.
            val scene = ImageComposeScene(width = 400, height = 200) {
                Box(
                    contentAlignment = Alignment.BottomStart,
                    modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { backgroundTaps++ } },
                ) {
                    SeekBar(
                        progress = 0.1f,
                        buffered = 0.2f,
                        scrubbed = scrubbed,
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
                scene.render(time * 1_000_000)
                scene.sendPointerEvent(type, Offset(x, y), timeMillis = time, type = PointerType.Touch)
                scene.render(time * 1_000_000)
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
    })
