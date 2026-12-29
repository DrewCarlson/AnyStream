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
package anystream.ui.util

import anystream.models.MetadataId
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import okio.Path.Companion.toOkioPath
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoilApi::class)
class RevalidatingCacheStrategyTest :
    FunSpec({
        fun picture(width: Int): ByteArray =
            ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, 10, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

        test("a picture that was missing is asked for again soon") {
            val time = Clock.System.now()
            var passed = Duration.ZERO
            val clock = object : Clock {
                override fun now() = time + passed
            }
            val strategy = RevalidatingCacheStrategy(clock) {}

            suspend fun isAsked(code: Int): Boolean {
                val stored = NetworkResponse(code = code, responseMillis = time.toEpochMilliseconds())
                val request = NetworkRequest("http://server/image/some-id/backdrop.jpg")
                return strategy.read(stored, request, Options(PlatformContext.INSTANCE)).request != null
            }
            isAsked(404) shouldBe false
            passed = 20.seconds
            isAsked(404) shouldBe true
            isAsked(200) shouldBe false
        }

        test("a picture that was replaced on the server is loaded again") {
            var width = 10
            val answers = CopyOnWriteArrayList<HttpStatusCode>()
            val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                routing {
                    get("/image/some-id/poster.jpg") {
                        val etag = "\"$width\""
                        call.response.header(HttpHeaders.ETag, etag)
                        val isSame = call.request.header(HttpHeaders.IfNoneMatch) == etag
                        answers += if (isSame) HttpStatusCode.NotModified else HttpStatusCode.OK
                        if (isSame) call.respond(HttpStatusCode.NotModified) else call.respondBytes(picture(width), ContentType.Image.PNG)
                    }
                }
            }.start()
            val folder = Files.createTempDirectory("image-cache")
            var passed = Duration.ZERO
            val clock = object : Clock {
                override fun now() = Clock.System.now() + passed
            }
            val changed = ChangedPictures(clock)
            val scope = CoroutineScope(Dispatchers.Default)
            lateinit var loader: ImageLoader
            val checks = PictureChecks(scope, { loader }, PlatformContext.INSTANCE)
            val strategy = RevalidatingCacheStrategy(clock, changed, checks::start)
            loader = ImageLoader
                .Builder(PlatformContext.INSTANCE)
                .memoryCache(null)
                .diskCache(DiskCache.Builder().directory(folder.toOkioPath()).build())
                .components {
                    add(KtorNetworkFetcherFactory(httpClient = { HttpClient() }, cacheStrategy = { strategy }))
                }.build()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .first()
                    .port

                val url = "http://127.0.0.1:$port/image/some-id/poster.jpg"

                suspend fun load(): Int =
                    loader
                        .execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build())
                        .shouldBeInstanceOf<SuccessResult>()
                        .image.width

                load() shouldBe 10
                load() shouldBe 10
                answers shouldBe listOf(HttpStatusCode.OK)
                // What is stored is shown at once and replaced for the next time.
                passed = 1.hours
                width = 20
                load() shouldBe 10
                load() shouldBe 10
                eventually(10.seconds) { load() shouldBe 20 }

                // Only a load starts a check, and not while the last one is still finishing.
                eventually(10.seconds) {
                    load() shouldBe 20
                    answers.last() shouldBe HttpStatusCode.NotModified
                }

                // Nobody has to wait for the time when the server tells about it.
                width = 30
                changed.add(MetadataId("other-id"))
                load() shouldBe 20
                changed.add(MetadataId("some-id"))
                load() shouldBe 30
                passed = 10.days
                width = 40
                load() shouldBe 40
            } finally {
                scope.cancel()
                loader.shutdown()
                server.stop(0, 0)
                folder.toFile().deleteRecursively()
            }
        }
    })
