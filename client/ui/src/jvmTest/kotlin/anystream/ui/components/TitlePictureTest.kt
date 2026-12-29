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
package anystream.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import coil3.ColorImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.CachePolicy
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val EARLIER = "https://pictures/earlier"
private const val STORED = "https://server/stored"

@OptIn(DelicateCoilApi::class, ExperimentalCoroutinesApi::class)
class TitlePictureTest :
    FunSpec({
        test("a picture that is still missing is asked for again, and the earlier one stays until it's there") {
            var isStored = false
            val asked = mutableListOf<Pair<Long, CachePolicy>>()
            val scheduler = TestCoroutineScheduler()
            SingletonImageLoader.setUnsafe { context ->
                ImageLoader
                    .Builder(context)
                    .coroutineContext(Dispatchers.Unconfined)
                    .fetcherCoroutineContext(Dispatchers.Unconfined)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .components {
                        add(
                            Fetcher.Factory<coil3.Uri> { data, options, _ ->
                                Fetcher {
                                    val isEarlier = data.toString() == EARLIER
                                    if (!isEarlier) asked += scheduler.currentTime to options.diskCachePolicy
                                    if (!isEarlier && !isStored) error("404")
                                    ImageFetchResult(
                                        ColorImage(if (isEarlier) Color.RED else Color.BLUE, 10, 10),
                                        isSampled = false,
                                        dataSource = DataSource.NETWORK,
                                    )
                                }
                            },
                        )
                    }.build()
            }
            var url by mutableStateOf<String?>(null)
            val scene = ImageComposeScene(20, 20, Density(1f), coroutineContext = StandardTestDispatcher(scheduler)) {
                TitlePicture(url, EARLIER, Modifier.fillMaxSize())
            }

            /** The colors in the middle, of every frame. Coil fades by the real clock. */
            fun advance(
                time: Duration,
                isFading: Boolean = false,
            ): Set<Int> {
                val end = scheduler.currentTime + time.inWholeMilliseconds
                val colors = mutableSetOf<Int>()
                while (scheduler.currentTime < end) {
                    scheduler.advanceTimeBy(20)
                    if (isFading) Thread.sleep(20)
                    scheduler.runCurrent()
                    scene.render(scheduler.currentTime * 1_000_000).use { image ->
                        Bitmap.makeFromImage(image).use { colors += it.getColor(10, 10) }
                    }
                }
                return colors
            }
            try {
                advance(1.seconds, isFading = true)
                asked.shouldBeEmpty()
                url = STORED
                // The page has changed, but not what is on it.
                advance(1.seconds) shouldBe setOf(Color.RED)
                asked shouldHaveSize 1
                advance(16.seconds) shouldBe setOf(Color.RED)
                // After 2, 4 and 8 seconds.
                asked shouldHaveSize 4
                asked.drop(1).map { it.second }.toSet() shouldBe setOf(CachePolicy.WRITE_ONLY)
                isStored = true
                while (asked.size < 5) advance(20.milliseconds)
                val fade = advance(1.seconds, isFading = true)
                // One color becomes the other, without the background between them.
                fade.forEach { (Color.getR(it) + Color.getB(it) in 250..260).shouldBeTrue() }
                advance(100.milliseconds) shouldBe setOf(Color.BLUE)
                advance(60.seconds)
                asked shouldHaveSize 5
            } finally {
                scene.close()
            }
        }
    })
