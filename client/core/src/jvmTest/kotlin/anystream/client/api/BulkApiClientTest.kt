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

import anystream.client.AnyStreamClientException
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.BulkAction
import anystream.models.api.BulkActionBody
import anystream.models.api.BulkActionResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent

class BulkApiClientTest :
    FunSpec({
        fun MockEngine.bodies() = requestHistory.map { json.decodeFromString<BulkActionBody>((it.body as TextContent).text) }

        test("titles are sent in one request") {
            val (core, engine) = fakeCore { respondJson("""{"changed":1,"notFound":["b"],"failed":["c"]}""") }
            val ids = listOf("a", "b", "c").map(::MetadataId)
            val response = BulkApiClient(core).change(BulkAction.ADD_TO_PLAYLIST, ids, "list")

            response shouldBe BulkActionResponse(1, listOf(MetadataId("b")), listOf(MetadataId("c")))
            response.unchanged shouldBe setOf(MetadataId("b"), MetadataId("c"))
            val request = engine.requestHistory.single()
            request.method shouldBe HttpMethod.Post
            request.url.encodedPath shouldBe "/api/media/bulk"
            engine.bodies() shouldBe listOf(BulkActionBody(ids, BulkAction.ADD_TO_PLAYLIST, "list"))
        }

        test("more titles than the server accepts are sent in parts, and a part that fails is reported") {
            val ids = List(BulkActionBody.MAX_TITLES * 2 + 1) { MetadataId("$it") }
            var requests = 0
            val (core, engine) = fakeCore {
                when (++requests) {
                    1 -> respondJson("""{"changed":499,"notFound":["7"]}""")
                    2 -> respondJson("{}", HttpStatusCode.InternalServerError)
                    else -> respondJson("""{"changed":1}""")
                }
            }
            val response = BulkApiClient(core).change(BulkAction.WATCHED, ids)

            engine.bodies().map { it.ids } shouldBe ids.chunked(BulkActionBody.MAX_TITLES)
            response shouldBe BulkActionResponse(500, listOf(MetadataId("7")), ids.subList(500, 1000))
        }

        test("nothing was changed when the first part fails") {
            val (core, engine) = fakeCore { respondJson("{}", HttpStatusCode.NotFound) }
            val ids = List(BulkActionBody.MAX_TITLES + 1) { MetadataId("$it") }
            shouldThrow<AnyStreamClientException> { BulkApiClient(core).change(BulkAction.WATCHED, ids) }
            engine.requestHistory.size shouldBe 1
        }
    })
