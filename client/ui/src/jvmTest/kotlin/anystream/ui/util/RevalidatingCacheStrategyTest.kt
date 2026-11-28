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

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.SuccessResult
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
import okio.Path.Companion.toOkioPath
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

class RevalidatingCacheStrategyTest :
    FunSpec({
        fun picture(width: Int): ByteArray =
            ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, 10, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

        test("a picture that was replaced on the server is loaded again") {
            var width = 10
            val answers = mutableListOf<HttpStatusCode>()
            val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                routing {
                    get("/poster.jpg") {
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
            val loader = ImageLoader
                .Builder(PlatformContext.INSTANCE)
                .memoryCache(null)
                .diskCache(DiskCache.Builder().directory(folder.toOkioPath()).build())
                .components {
                    add(
                        KtorNetworkFetcherFactory(httpClient = { HttpClient() }, cacheStrategy = { RevalidatingCacheStrategy(clock) }),
                    )
                }.build()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .first()
                    .port

                suspend fun load(): Int =
                    loader
                        .execute(ImageRequest.Builder(PlatformContext.INSTANCE).data("http://127.0.0.1:$port/poster.jpg").build())
                        .shouldBeInstanceOf<SuccessResult>()
                        .image.width

                load() shouldBe 10
                load() shouldBe 10
                answers shouldBe listOf(HttpStatusCode.OK)
                passed = 1.hours
                load() shouldBe 10
                width = 20
                load() shouldBe 20
                answers shouldBe listOf(HttpStatusCode.OK, HttpStatusCode.NotModified, HttpStatusCode.OK)
            } finally {
                loader.shutdown()
                server.stop(0, 0)
                folder.toFile().deleteRecursively()
            }
        }
    })
