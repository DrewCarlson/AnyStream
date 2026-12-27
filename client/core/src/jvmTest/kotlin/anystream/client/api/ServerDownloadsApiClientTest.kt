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
import anystream.models.AcquisitionId
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode

class ServerDownloadsApiClientTest :
    FunSpec({
        val clientId = DownloadClientId("client")
        val body = DownloadClientBody(DownloadClientSettings(DownloadClientType.SABNZBD, "SABnzbd", url = "http://sab.test"))

        test("each action has a request of its own") {
            val urls = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                urls += "${request.method.value} ${request.url.encodedPath}?${request.url.encodedQuery}"
                respondJson("{}")
            }
            val client = ServerDownloadsApiClient(core)
            client.getDownloads().downloads.shouldBeEmpty()
            client.getFiles(clientId, "abc").shouldBeEmpty()
            client.pause(clientId, "abc")
            client.resume(clientId, "abc")
            client.remove(clientId, "abc", withFiles = true)
            client.getClients().shouldBeEmpty()
            client.deleteClient(clientId)
            urls shouldBe listOf(
                "GET /api/client-downloads?",
                "GET /api/client-downloads/client/abc/files?",
                "POST /api/client-downloads/client/abc/pause?",
                "POST /api/client-downloads/client/abc/resume?",
                "DELETE /api/client-downloads/client/abc?withFiles=true",
                "GET /api/download-clients?",
                "DELETE /api/download-clients/client?",
            )
            engine.close()
        }

        test("an id with special characters stays one part of the address") {
            val paths = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                paths += request.url.encodedPath
                respondJson("{}")
            }
            ServerDownloadsApiClient(core).pause(clientId, "a/b?c")
            paths shouldBe listOf("/api/client-downloads/client/a%2Fb%3Fc/pause")
            engine.close()
        }

        test("links and files are added with the same request") {
            val bodies = mutableListOf<AddClientDownloadBody>()
            val (core, engine) = fakeCore { request ->
                bodies += json.decodeFromString<AddClientDownloadBody>(request.body.toByteArray().decodeToString())
                respondJson("""{"clientId":"client","acquisitionId":"abc"}""")
            }
            val client = ServerDownloadsApiClient(core)
            client.addLink("magnet:?xt=urn:btih:abc").acquisitionId shouldBe AcquisitionId("abc")
            client.addFile("Movie.nzb", "PG56Yj4=").clientId shouldBe clientId
            bodies[0].link shouldBe "magnet:?xt=urn:btih:abc"
            bodies[0].file.shouldBeNull()
            bodies[1].link.shouldBeNull()
            bodies[1].file shouldBe "PG56Yj4="
            bodies[1].fileName shouldBe "Movie.nzb"
            engine.close()
        }

        test("settings are saved and checked") {
            val urls = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                urls += "${request.method.value} ${request.url.encodedPath}"
                if (request.url.encodedPath.endsWith("/check")) {
                    respondJson("""{"isWorking":false,"problem":"FROM_A_NEWER_SERVER"}""")
                } else {
                    respondJson("""{"id":"client","settings":{"type":"SABNZBD","name":"SABnzbd","url":"http://sab.test"}}""")
                }
            }
            val client = ServerDownloadsApiClient(core)
            client.createClient(body).id shouldBe clientId
            client.updateClient(clientId, body).settings.name shouldBe "SABnzbd"
            val check = client.checkClient(body)
            check.isWorking shouldBe false
            check.problem.shouldBeNull()
            urls shouldBe listOf("POST /api/download-clients", "PUT /api/download-clients/client", "POST /api/download-clients/check")
            engine.close()
        }

        test("the reason why a client didn't do it is known") {
            val (core, engine) = fakeCore { respondJson("""{"problem":"LOGIN_REFUSED"}""", HttpStatusCode.ServiceUnavailable) }
            val client = ServerDownloadsApiClient(core)
            shouldThrow<ServerDownloadsException> { client.getDownloads() }.problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
            shouldThrow<ServerDownloadsException> { client.pause(clientId, "abc") }.problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
            engine.close()
        }

        test("any other failure is one of the server") {
            val (core, engine) = fakeCore { respondError(HttpStatusCode.InternalServerError) }
            shouldThrow<AnyStreamClientException> { ServerDownloadsApiClient(core).getDownloads() }
            engine.close()
        }
    })
