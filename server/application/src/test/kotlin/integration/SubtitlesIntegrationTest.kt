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
package anystream.integration

import anystream.db.MediaLinkDao
import anystream.db.TestLibrary
import anystream.models.ContentAccess
import anystream.models.InviteCode
import anystream.models.Permission
import anystream.models.api.CreateInviteBody
import anystream.models.api.CreateUserBody
import anystream.models.api.OnlineSubtitle
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingView
import anystream.models.api.SubtitleDownloadRequest
import anystream.models.api.SubtitleDownloadResponse
import anystream.models.api.SubtitleDownloads
import anystream.models.api.SubtitleSearchResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private const val SECRET = "very-secret-key"

class SubtitlesIntegrationTest :
    FunSpec({
        test("subtitles are found, stored and removed by users who manage the collection") {
            var content = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
            var downloads = 0
            integrationTest(
                httpHandler = { request ->
                    when {
                        request.url.host == "files.invalid" -> {
                            respond(content)
                        }

                        request.url.host != "api.opensubtitles.com" -> {
                            null
                        }

                        request.url.encodedPath.endsWith("/download") -> {
                            downloads++
                            respond("""{"link":"https://files.invalid/1.srt"}""")
                        }

                        else -> {
                            respond("""{"data":[{"attributes":{"language":"en","release":"Release","files":[{"file_id":1}]}}]}""")
                        }
                    }
                },
            ) {
                val admin = signupAdmin()
                val viewer = signupViewer(admin)
                val movie = TestLibrary(db).addMovie("movie")
                val video = MediaLinkDao(db).findByMetadataId(movie, ContentAccess.All).single().id
                val path = "/api/subtitles/$video"

                suspend fun findDownloads() = client.get(path) { withSession(admin) }.body<SubtitleDownloads>()

                suspend fun search() = client.get("$path/search?language=en") { withSession(admin) }.body<SubtitleSearchResponse>()

                suspend fun download(subtitle: OnlineSubtitle) =
                    client
                        .post(path) {
                            withSession(admin)
                            contentType(ContentType.Application.Json)
                            setBody(SubtitleDownloadRequest(subtitle))
                        }.body<SubtitleDownloadResponse>()

                client.get(path) { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/subtitles/unknown") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                client.get("$path/search?language=nonsense") { withSession(admin) }.status shouldBe HttpStatusCode.UnprocessableEntity
                findDownloads().problem.shouldNotBeNull() shouldContain "API key"
                search().problem.shouldNotBeNull() shouldContain "API key"

                suspend fun saveKey(value: String) =
                    client.put("/api/settings/subtitles.opensubtitles_key") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(SettingUpdateRequest(value))
                    }
                saveKey(SECRET).bodyAsText().contains(SECRET) shouldBe false
                client.get("/api/settings") { withSession(admin) }.run {
                    bodyAsText().contains(SECRET) shouldBe false
                    // Saving what is shown keeps the secret.
                    saveKey(body<List<SettingView>>().single { it.key == "subtitles.opensubtitles_key" }.value)
                }
                db.fetchValue("SELECT value FROM setting WHERE key = 'subtitles.opensubtitles_key'") shouldBe SECRET

                findDownloads() shouldBe SubtitleDownloads(problem = null, language = "eng")
                val subtitle = search().subtitles.single()
                val track = download(subtitle).track.shouldNotBeNull()
                track.language shouldBe "eng"
                track.isExternal shouldBe true
                // It doesn't count twice.
                download(subtitle).track shouldBe track
                downloads shouldBe 1

                content = "nothing that can be read"
                download(subtitle.copy(fileId = "2")).problem.shouldNotBeNull() shouldContain "Couldn't read"

                val stored = findDownloads().subtitles.single()
                stored.title shouldBe "Release"
                client.delete("$path/${stored.id}") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.delete("$path/${stored.id}") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                client.delete("$path/${stored.id}") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                findDownloads().subtitles.shouldBeEmpty()
            }
        }
    })

private suspend fun IntegrationTestScope.signupViewer(admin: String): String {
    val invite = client
        .post("/api/users/invite") {
            withSession(admin)
            contentType(ContentType.Application.Json)
            setBody(CreateInviteBody(setOf(Permission.ViewCollection)))
        }.body<InviteCode>()
    val response = client.post("/api/users") {
        contentType(ContentType.Application.Json)
        setBody(CreateUserBody("viewer", "supersecret", invite.secret))
    }
    return checkNotNull(response.headers[IntegrationTestScope.SESSION_HEADER])
}
