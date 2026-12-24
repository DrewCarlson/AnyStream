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
import anystream.models.api.CinemaProgram
import anystream.models.api.CinemaVideo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.cancel
import java.io.IOException

class CinemaApiClientTest :
    FunSpec({
        suspend fun findVideos(
            startsOver: Boolean = false,
            handler: MockRequestHandler,
        ): List<CinemaVideo> {
            val (core, engine) = fakeCore(handler = handler)
            return try {
                CinemaApiClient(core).findVideos(MediaLinkId("file"), startsOver)
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }

        test("the videos before a movie are loaded in their order") {
            val videos = listOf(CinemaVideo(MediaLinkId("trailer"), "Movie"), CinemaVideo(MediaLinkId("welcome")))
            findVideos { request ->
                request.url.encodedPath shouldBe "/api/cinema/program/file"
                request.url.parameters["startsOver"] shouldBe null
                respondJson(json.encodeToString(CinemaProgram(videos)))
            } shouldBe videos
            findVideos(startsOver = true) { request ->
                request.url.parameters["startsOver"] shouldBe "true"
                respondJson(json.encodeToString(CinemaProgram()))
            }.shouldBeEmpty()
        }

        test("the movie starts when they can't be loaded") {
            findVideos { respondError(HttpStatusCode.NotFound) }.shouldBeEmpty()
            findVideos { throw IOException("offline") }.shouldBeEmpty()
        }
    })
