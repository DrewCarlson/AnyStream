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
package anystream.integration

import anystream.config.AnyStreamConfig
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.api.AddTorrentBody
import anystream.models.api.TorrentError
import anystream.models.api.TorrentProblem
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import qbittorrent.models.Torrent

private const val HASH = "0123456789abcdef0123456789abcdef01234567"
private val CREDENTIALS = AnyStreamConfig.QbittorrentCredentials("http://qbittorrent.test", "admin", "secret")

/** Without torrents, and with the login that is given. */
private fun qBittorrent(login: String): ExternalHttpHandler =
    { request ->
        when {
            request.url.host != "qbittorrent.test" -> null
            request.url.encodedPath == "/api/v2/auth/login" -> respond(login)
            login != "Ok." -> respond("Forbidden", HttpStatusCode.Forbidden)
            else -> respond("[]", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
    }

private suspend fun HttpResponse.shouldFailWith(
    expected: HttpStatusCode,
    problem: TorrentProblem,
) {
    status shouldBe expected
    body<TorrentError>().problem shouldBe problem
}

class TorrentsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.add(
            session: String,
            url: String,
        ): HttpResponse =
            client.post("/api/torrents") {
                withSession(session)
                contentType(ContentType.Application.Json)
                setBody(AddTorrentBody(url))
            }

        test("problems are told with a status and a reason") {
            integrationTest(qbittorrent = CREDENTIALS, httpHandler = qBittorrent(login = "Ok.")) {
                val admin = signupAdmin()
                client.get("/api/torrents") { withSession(admin) }.body<List<Torrent>>() shouldBe emptyList()
                add(admin, "magnet:?xt=urn:btih:$HASH").status shouldBe HttpStatusCode.NoContent
                add(admin, "https://example.com").shouldFailWith(HttpStatusCode.UnprocessableEntity, TorrentProblem.INVALID_MAGNET_LINK)
                val torrent = "/api/torrents/$HASH"
                listOf("pause", "resume").forEach { action ->
                    client
                        .post("$torrent/$action") { withSession(admin) }
                        .shouldFailWith(HttpStatusCode.NotFound, TorrentProblem.NOT_FOUND)
                }
                client.delete(torrent) { withSession(admin) }.shouldFailWith(HttpStatusCode.NotFound, TorrentProblem.NOT_FOUND)
                val invalid = client.delete("$torrent?deleteFiles=maybe") { withSession(admin) }
                invalid.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }

        test("a refused login isn't an empty list") {
            integrationTest(qbittorrent = CREDENTIALS, httpHandler = qBittorrent(login = "Fails.")) {
                val admin = signupAdmin()
                client
                    .get("/api/torrents") { withSession(admin) }
                    .shouldFailWith(HttpStatusCode.ServiceUnavailable, TorrentProblem.LOGIN_REFUSED)
            }
        }

        test("only those who manage downloads are told that there is no qBittorrent") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val downloader = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                client.get("/api/torrents") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client
                    .get("/api/torrents") { withSession(downloader) }
                    .shouldFailWith(HttpStatusCode.ServiceUnavailable, TorrentProblem.NOT_CONFIGURED)
            }
        }
    })
