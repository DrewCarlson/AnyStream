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
package anystream.ui.util

import anystream.client.AnyStreamClient
import anystream.client.SessionManager
import anystream.ui.music.NoStorage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.ContentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import okio.Path.Companion.toOkioPath
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ImageInterceptorTest :
    FunSpec({
        fun picture(width: Int): ByteArray =
            ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, 10, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

        test("a slow server doesn't hold up the picture of a download, and its own one is there the next time") {
            val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                routing {
                    get("/api/image/some-id/poster.jpg") {
                        delay(1500.milliseconds)
                        call.respondBytes(picture(20), ContentType.Image.PNG)
                    }
                }
            }.start()
            val folder = Files.createTempDirectory("image-interceptor")
            val stored = folder.resolve("stored.png").apply { writeBytes(picture(10)) }
            val port = server.engine
                .resolvedConnectors()
                .first()
                .port
            val client = AnyStreamClient(
                serverUrl = "http://127.0.0.1:$port",
                httpClient = HttpClient { install(WebSockets) },
                sessionManager = SessionManager(NoStorage),
                dataStore = NoStorage,
            )
            val scope = CoroutineScope(Dispatchers.Default)
            lateinit var loader: ImageLoader
            val checks = PictureChecks(scope, { loader }, PlatformContext.INSTANCE)
            loader = ImageLoader
                .Builder(PlatformContext.INSTANCE)
                .memoryCache(null)
                .diskCache(DiskCache.Builder().directory(folder.resolve("cache").toOkioPath()).build())
                .components {
                    add(client.asImageInterceptor(findStored = { stored.toUri().toString() }, onSlow = checks::start))
                    add(KtorNetworkFetcherFactory(httpClient = { HttpClient() }))
                }.build()
            try {
                val request = ImageRequest
                    .Builder(
                        PlatformContext.INSTANCE,
                    ).data("http://127.0.0.1:$port/api/image/some-id/poster.jpg")
                    .build()

                suspend fun load(): Int =
                    loader
                        .execute(request)
                        .shouldBeInstanceOf<SuccessResult>()
                        .image.width

                load() shouldBe 10
                eventually(15.seconds) { load() shouldBe 20 }
            } finally {
                scope.cancel()
                loader.shutdown()
                server.stop(0, 0)
                folder.toFile().deleteRecursively()
            }
        }
    })
