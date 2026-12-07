/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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

import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.cancel
import java.io.IOException

class ThemeApiClientTest :
    FunSpec({
        suspend fun getTheme(handler: MockRequestHandler): ThemeMusic? {
            val (core, engine) = fakeCore(handler = handler)
            return try {
                ThemeApiClient(core).getTheme(MetadataId("movie"))
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }

        test("the music of a title is loaded with its type") {
            val music = getTheme { request ->
                request.url.encodedPath shouldBe "/api/media/movie/theme"
                respond(byteArrayOf(1, 2), headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"))
            }.shouldNotBeNull()
            music.data.toList() shouldBe listOf<Byte>(1, 2)
            music.contentType shouldBe "audio/mpeg"
        }

        test("a title without music, or a server that can't be reached, is no error") {
            getTheme { respondError(HttpStatusCode.NotFound) } shouldBe null
            getTheme { respond(ByteArray(0)) } shouldBe null
            getTheme { throw IOException("offline") } shouldBe null
        }
    })
