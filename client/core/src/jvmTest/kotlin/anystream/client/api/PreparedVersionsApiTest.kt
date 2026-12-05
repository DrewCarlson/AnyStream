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

import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.content.TextContent

class PreparedVersionsApiTest :
    FunSpec({
        test("versions of a title are listed, also with states of newer servers") {
            val urls = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                urls += "${request.method.value} ${request.url.encodedPath}?${request.url.encodedQuery}"
                respondJson(
                    """{"versions":[{"id":1,"title":"A","quality":{"height":720,"bitrate":3000000},"state":"NEW","other":1}],""" +
                        """"total":1,"counts":{"NEW":1},"usedBytes":5,"qualities":[]}""",
                )
            }
            val client = PreparedVersionsApiClient(core)
            client.list(MetadataId("a"), limit = 10).run {
                versions.single().state shouldBe null
                counts shouldBe mapOf("NEW" to 1)
                maxBytes shouldBe null
            }
            client.list(state = PreparedVersionState.READY, offset = 5, limit = 10)
            client.deleteAll(PreparedVersionState.FAILED)
            urls shouldBe listOf(
                "GET /api/prepared-versions?metadataId=a&offset=0&limit=10",
                "GET /api/prepared-versions?state=READY&offset=5&limit=10",
                "DELETE /api/prepared-versions?state=FAILED",
            )
            engine.close()
        }

        test("a version is ordered for a title or a library") {
            val bodies = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                bodies += (request.body as TextContent).text
                respondJson("""{"added":2}""")
            }
            val client = PreparedVersionsApiClient(core)
            val quality = VideoQuality(720, 3_000_000)
            client.order(quality, MetadataId("a")) shouldBe 2
            client.orderUnwatched(quality, LibraryId("b")) shouldBe 2
            bodies.map { ("metadataId\":\"a" in it) to ("libraryId\":\"b" in it) } shouldBe listOf(true to false, false to true)
            engine.close()
        }
    })
