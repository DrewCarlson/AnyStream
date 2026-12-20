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
package anystream.client.api

import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.api.Scene
import anystream.models.api.chapterName
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.cancel
import java.io.IOException
import kotlin.time.Duration.Companion.minutes

class SceneApiClientTest :
    FunSpec({
        suspend fun getScenes(handler: MockRequestHandler): List<Scene> {
            val (core, engine) = fakeCore(handler = handler)
            return try {
                SceneApiClient(core).getScenes(MediaLinkId("file"))
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }

        test("the pictures of scenes get the address of the server") {
            val scene = Scene("Opening", 1.minutes, "/api/image/previews/file/60000.jpg")
            val scenes = getScenes { request ->
                request.url.encodedPath shouldBe "/api/medialink/file/scenes"
                respond(json.encodeToString(listOf(scene)), headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
            scenes shouldBe listOf(scene.copy(pictureUrl = "https://test.local/api/image/previews/file/60000.jpg"))
        }

        test("a server that doesn't know scenes, or can't be reached, is no error") {
            getScenes { respondError(HttpStatusCode.NotFound) }.shouldBeEmpty()
            getScenes { respond("<html>", headers = headersOf(HttpHeaders.ContentType, "text/html")) }.shouldBeEmpty()
            getScenes { throw IOException("offline") }.shouldBeEmpty()
        }

        test("chapters without a name are numbered") {
            chapterName("Opening", 0) shouldBe "Opening"
            chapterName(" ", 1) shouldBe "Chapter 2"
            chapterName(null, 2) shouldBe "Chapter 3"
        }
    })
