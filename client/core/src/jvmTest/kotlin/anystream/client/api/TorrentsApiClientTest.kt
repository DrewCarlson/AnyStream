/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
import anystream.models.api.TorrentProblem
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode

class TorrentsApiClientTest :
    FunSpec({
        test("torrents are changed with requests that aren't only reading") {
            val urls = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                urls += "${request.method.value} ${request.url.encodedPath}?${request.url.encodedQuery}"
                respondJson("[]")
            }
            val client = TorrentsApiClient(core)
            client.getTorrents().shouldBeEmpty()
            client.getTorrentFiles("abc").shouldBeEmpty()
            client.addTorrent("magnet:?xt=urn:btih:abc")
            client.pauseTorrent("abc")
            client.resumeTorrent("abc")
            client.deleteTorrent("abc", deleteFiles = true)
            urls shouldBe listOf(
                "GET /api/torrents?",
                "GET /api/torrents/abc/files?",
                "POST /api/torrents?",
                "POST /api/torrents/abc/pause?",
                "POST /api/torrents/abc/resume?",
                "DELETE /api/torrents/abc?deleteFiles=true",
            )
            engine.close()
        }

        test("the reason why qBittorrent didn't do it is known") {
            val (core, engine) = fakeCore { respondJson("""{"problem":"LOGIN_REFUSED"}""", HttpStatusCode.ServiceUnavailable) }
            val client = TorrentsApiClient(core)
            shouldThrow<TorrentException> { client.getTorrents() }.problem shouldBe TorrentProblem.LOGIN_REFUSED
            shouldThrow<TorrentException> { client.pauseTorrent("abc") }.problem shouldBe TorrentProblem.LOGIN_REFUSED
            engine.close()
        }

        test("any other failure is one of the server") {
            val (core, engine) = fakeCore { respondError(HttpStatusCode.InternalServerError) }
            shouldThrow<AnyStreamClientException> { TorrentsApiClient(core).getTorrents() }
            engine.close()
        }
    })
