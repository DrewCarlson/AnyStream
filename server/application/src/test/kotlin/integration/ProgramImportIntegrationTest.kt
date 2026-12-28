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

import anystream.models.ContentAccess
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.MediaKind
import anystream.models.api.ConnectProgramBody
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.HandOverBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewPage
import anystream.models.api.ProgramProblemsResponse
import anystream.models.api.ProgramSourcesResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.TvShowsResponse
import anystream.service.imports.programs.FakeEpisode
import anystream.service.imports.programs.FakeFile
import anystream.service.imports.programs.FakeMovie
import anystream.service.imports.programs.FakeProwlarr
import anystream.service.imports.programs.FakeRadarr
import anystream.service.imports.programs.FakeShow
import anystream.service.imports.programs.FakeSonarr
import anystream.service.imports.programs.PROGRAM_SECRETS
import anystream.service.imports.programs.PROWLARR
import anystream.service.imports.programs.PROWLARR_KEY
import anystream.service.imports.programs.RADARR
import anystream.service.imports.programs.RADARR_KEY
import anystream.service.imports.programs.SONARR
import anystream.service.imports.programs.SONARR_KEY
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.datetime.LocalDate
import java.nio.file.FileSystem
import java.nio.file.Files
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile

private const val IMPORTS = "/api/admin/program-imports"

private val MEMENTO =
    """
    /media
    └── [Movies]/Memento (2000)/Memento (2000).mkv
    """.trimIndent()

private val PITT =
    """
    /media
    └── [TV]/The Pitt (2025)/Season 1
        ├── The Pitt - S01E01 - Pilot.mkv
        └── The Pitt - S01E02 - Episode 2.mkv
    """.trimIndent()

private fun FileSystem.listLibrary(folder: String = "/media/Movies"): List<String> =
    Files.walk(getPath(folder)).use { paths ->
        paths
            .filter { it.isRegularFile() }
            .map { "$it ${it.fileSize()} ${it.getLastModifiedTime()}" }
            .sorted()
            .toList()
    }

class ProgramImportIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.send(
            session: String,
            method: HttpMethod,
            path: String,
            body: Any? = null,
        ): HttpResponse =
            client.request("$IMPORTS$path") {
                this.method = method
                withSession(session)
                contentType(ContentType.Application.Json)
                if (body != null) setBody(body)
            }

        suspend fun IntegrationTestScope.awaitPreview(session: String): ProgramPreview =
            awaitValue("the preview") {
                send(session, HttpMethod.Get, "/preview").body<ProgramPreview>().takeIf { !it.isRunning }
            }

        test("the movies of Radarr are shown and no file is touched") {
            val radarr = FakeRadarr()
            integrationTest(
                libraryFileTree = MEMENTO,
                httpHandler = { request -> if (radarr.isFor(request)) radarr.answer(this, request) else null },
            ) {
                val admin = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, admin)
                val files = fs.listLibrary()
                radarr.movies =
                    listOf(FakeMovie(77, "Memento", path = "/movies/Memento (2000)"), FakeMovie(5, "Elsewhere", path = "/other/x"))

                send(admin, HttpMethod.Get, "/preview").status shouldBe HttpStatusCode.NoContent
                val connection = send(admin, HttpMethod.Post, "/connect", ConnectProgramBody(ImportProgram.RADARR, RADARR, RADARR_KEY))
                    .body<ProgramConnectionInfo>()
                connection.name shouldBe "Movies"
                val folders = listOf(ImportFolder("/movies", "/media/Movies"))
                val body = PreviewProgramBody(connection.connectionId, folders)
                send(admin, HttpMethod.Post, "/preview", body).status shouldBe HttpStatusCode.Accepted
                val preview = awaitPreview(admin)
                preview.problem.shouldBeNull()
                val page = send(admin, HttpMethod.Get, "/preview/titles?group=NEW").body<ProgramPreviewPage>()
                page.items.single().run {
                    title shouldBe "Memento"
                    metadataId.shouldNotBeNull()
                }
                send(admin, HttpMethod.Get, "/preview/titles?group=Unknown").status shouldBe HttpStatusCode.UnprocessableEntity
                send(admin, HttpMethod.Post, "/preview/import", ImportProgramBody("other")).status shouldBe HttpStatusCode.Conflict

                send(admin, HttpMethod.Delete, "/connections/${connection.connectionId}").status shouldBe HttpStatusCode.OK
                send(admin, HttpMethod.Post, "/preview", body).status shouldBe HttpStatusCode.NotFound
                fs.listLibrary() shouldBe files
                radarr.shouldOnlyBeRead()
            }
        }

        test("the shows of Sonarr are imported and no file is touched") {
            val sonarr = FakeSonarr()
            integrationTest(
                libraryFileTree = PITT,
                httpHandler = { request -> if (sonarr.isFor(request)) sonarr.answer(this, request) else null },
            ) {
                val admin = signupAdmin()
                val library = waitForLibrary(MediaKind.TV, admin)
                val showId = client
                    .request("/api/library/${library.id.value}") { withSession(admin) }
                    .body<TvShowsResponse>()
                    .tvShows
                    .single()
                    .id
                awaitValue("the seasons") {
                    client
                        .request("/api/media/${showId.value}") { withSession(admin) }
                        .body<TvShowResponse>()
                        .takeIf { it.seasons.isNotEmpty() }
                }
                val files = fs.listLibrary("/media/TV")
                val file = "/The Pitt (2025)/Season 1/The Pitt - S01E01 - Pilot.mkv"
                sonarr.shows = listOf(
                    FakeShow(
                        tvdbId = 448176,
                        tmdbId = 250307,
                        title = "The Pitt",
                        path = "/tv/The Pitt (2025)",
                        episodes = listOf(
                            FakeEpisode(1, 1, fileId = 5, title = "7:00 A.M.", airsOn = LocalDate(2025, 1, 9)),
                            FakeEpisode(1, 2, title = "8:00 A.M.", airsOn = LocalDate(2025, 1, 9)),
                            FakeEpisode(1, 3, title = "9:00 A.M.", airsOn = LocalDate(2025, 1, 16)),
                            FakeEpisode(1, 4, title = "10:00 A.M.", airsOn = LocalDate(2025, 1, 23)),
                        ),
                        files = listOf(FakeFile(5, "/tv$file", fs.getPath("/media/TV$file").fileSize())),
                    ),
                )

                val connect = ConnectProgramBody(ImportProgram.SONARR, SONARR, SONARR_KEY)
                val connection = send(admin, HttpMethod.Post, "/connect", connect).body<ProgramConnectionInfo>()
                connection.name shouldBe "Shows"
                val body = PreviewProgramBody(connection.connectionId, listOf(ImportFolder("/tv", "/media/TV")))
                send(admin, HttpMethod.Post, "/preview", body).status shouldBe HttpStatusCode.Accepted
                val preview = awaitPreview(admin)
                preview.problem.shouldBeNull()
                val page = send(admin, HttpMethod.Get, "/preview/titles?group=NEW").body<ProgramPreviewPage>()
                page.items.single().run {
                    title shouldBe "The Pitt"
                    metadataId shouldBe showId
                }
                send(admin, HttpMethod.Post, "/preview/import", ImportProgramBody(preview.id)).status shouldBe HttpStatusCode.Accepted
                val sources = awaitValue("the import") {
                    send(admin, HttpMethod.Get, "").body<ProgramSourcesResponse>().takeIf { it.run?.isRunning == false }
                }
                sources.run?.problem.shouldBeNull()
                val source = sources.sources.single()
                source.titleCount shouldBe 1
                source.managedCount shouldBe 1
                val logs = client.request("/api/admin/logs") { withSession(admin) }.bodyAsText()
                val shown = logs + send(admin, HttpMethod.Get, "").bodyAsText()
                PROGRAM_SECRETS.forEach { shown shouldNotContain it }

                val url = "/${source.id}/handover"
                send(admin, HttpMethod.Post, url, HandOverBody()).status shouldBe HttpStatusCode.UnprocessableEntity
                fs.listLibrary("/media/TV") shouldBe files
                sonarr.shouldOnlyBeRead()
            }
        }

        test("the sites of Prowlarr are imported, and secrets stay where they are") {
            val prowlarr = FakeProwlarr()
            prowlarr.sites = listOf(
                FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si", priority = 3),
                FakeProwlarr.Site(2, "Private", "https://private.test"),
            )
            integrationTest(httpHandler = { request -> if (prowlarr.isFor(request)) prowlarr.answer(this, request) else null }) {
                val admin = signupAdmin()
                val connect = ConnectProgramBody(ImportProgram.PROWLARR, PROWLARR, PROWLARR_KEY)
                val connection = send(admin, HttpMethod.Post, "/connect", connect).body<ProgramConnectionInfo>()
                send(admin, HttpMethod.Post, "/preview", PreviewProgramBody(connection.connectionId)).status shouldBe
                    HttpStatusCode.Accepted
                val preview = awaitPreview(admin)
                preview.others.map { it.group } shouldBe listOf(ProgramPreviewGroup.NEW, ProgramPreviewGroup.NOT_POSSIBLE)
                send(admin, HttpMethod.Post, "/preview/import", ImportProgramBody(preview.id)).status shouldBe HttpStatusCode.Accepted
                val sources = awaitValue("the import") {
                    send(admin, HttpMethod.Get, "").body<ProgramSourcesResponse>().takeIf { it.run?.isRunning == false }
                }
                sources.run?.problem.shouldBeNull()
                val source = sources.sources.single()
                source.siteCount shouldBe 1
                source.problemCount shouldBe 1
                send(admin, HttpMethod.Get, "/preview").status shouldBe HttpStatusCode.NoContent

                send(admin, HttpMethod.Get, "/${source.id}/problems")
                    .body<ProgramProblemsResponse>()
                    .problems
                    .single()
                    .title shouldBe
                    "Private"
                send(admin, HttpMethod.Get, "/${source.id}/handover").body<ProgramHandoverInfo>().run {
                    managedCount shouldBe 0
                    isAnswering shouldBe true
                }
                send(admin, HttpMethod.Post, "/${source.id}/handover", HandOverBody()).run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldContain "Turn off Prowlarr"
                }
                val logs = client.request("/api/admin/logs") { withSession(admin) }.bodyAsText()
                val shown = logs + send(admin, HttpMethod.Get, "").bodyAsText()
                PROGRAM_SECRETS.forEach { shown shouldNotContain it }

                send(admin, HttpMethod.Delete, "/${source.id}").status shouldBe HttpStatusCode.OK
                send(admin, HttpMethod.Delete, "/${source.id}").status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Get, "").body<ProgramSourcesResponse>().sources.shouldBeEmpty()
                prowlarr.shouldOnlyBeRead()
            }
        }

        test("problems are explained without the key") {
            integrationTest {
                val admin = signupAdmin()
                send(admin, HttpMethod.Post, "/connect", mapOf("key" to RADARR_KEY)).run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldNotContain RADARR_KEY
                }
                send(admin, HttpMethod.Post, "/connect", ConnectProgramBody(ImportProgram.RADARR, "ftp://x", RADARR_KEY)).run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldContain "Enter a server address"
                }
                client.request("/api/admin/logs") { withSession(admin) }.bodyAsText() shouldNotContain RADARR_KEY
            }
        }

        test("only administrators can import, and not with an API key") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val key = client
                    .request("/api/api-keys") {
                        method = HttpMethod.Post
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(CreateApiKeyBody("Script", isReadOnly = false))
                    }.body<CreateApiKeyResponse>()
                    .key
                listOf(
                    HttpMethod.Get to "",
                    HttpMethod.Post to "/connect",
                    HttpMethod.Delete to "/connections/x",
                    HttpMethod.Get to "/preview",
                    HttpMethod.Post to "/preview",
                    HttpMethod.Get to "/preview/titles",
                    HttpMethod.Post to "/preview/import",
                    HttpMethod.Delete to "/run",
                    HttpMethod.Get to "/x/problems",
                    HttpMethod.Get to "/x/handover",
                    HttpMethod.Post to "/x/handover",
                    HttpMethod.Delete to "/x/handover",
                    HttpMethod.Delete to "/x",
                ).forEach { (method, path) ->
                    withClue("$method $path") {
                        client.request("$IMPORTS$path") { this.method = method }.status shouldBe HttpStatusCode.Unauthorized
                        send(viewer, method, path).status shouldBe HttpStatusCode.Forbidden
                        client
                            .request("$IMPORTS$path") {
                                this.method = method
                                bearerAuth(key)
                            }.status
                            .isRefused() shouldBe true
                    }
                }
            }
        }
    })

private fun HttpStatusCode.isRefused(): Boolean = this == HttpStatusCode.Unauthorized || this == HttpStatusCode.Forbidden
