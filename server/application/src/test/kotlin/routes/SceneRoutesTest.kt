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
package anystream.routes

import anystream.data.UserSession
import anystream.jobs.PreviewStore
import anystream.json
import anystream.models.ContentAccess
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.Scene
import anystream.service.stream.ChapterProvider
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.fileVersion
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

class SceneRoutesTest :
    FunSpec({
        val limited = ContentAccess(emptySet(), maxAge = 12)

        /** The token of a request is the id of its user, "child" can't see the file and "stranger" nothing. */
        fun withServer(
            store: PreviewStore,
            provider: ChapterProvider,
            block: suspend HttpClient.() -> Unit,
        ) = testApplication {
            application {
                install(ContentNegotiation) { json(json) }
                install(Authentication) {
                    bearer {
                        authenticate {
                            UserSession(UserId(it.token), if (it.token == "stranger") emptySet() else setOf(Permission.ViewCollection))
                        }
                    }
                }
                install(PermissionAuthorization) {
                    global(Permission.Global)
                    extract { (it as UserSession).permissions }
                }
                routing { SceneRoutes(provider, store).init(this) }
            }
            client.block()
        }

        test("the chapters of a file with pictures are its scenes") {
            val fs = Jimfs.newFileSystem(Configuration.unix())
            val movie = fs.getPath("/movie.mkv").apply { writeText("movie") }
            val link = MediaLinkId("link")
            val mediaLink = mockk<MediaLink> { every { filePath } returns "/movie.mkv" }
            val queries = mockk<StreamServiceQueries> {
                coEvery { fetchAccess(any(), any()) } returns ContentAccess.All
                coEvery { fetchAccess(UserId("child"), any()) } returns limited
                coEvery { fetchMediaLink(link, ContentAccess.All) } returns mediaLink
                coEvery { fetchMediaLink(link, limited) } returns null
            }
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns MediaInfo(
                    formats = setOf("matroska"),
                    runtime = 90.minutes,
                    video = null,
                    audio = null,
                    chapters = listOf(
                        MediaInfo.Chapter(0.minutes, 5.minutes, "Intro"),
                        MediaInfo.Chapter(5.minutes, 90.minutes, null),
                    ),
                )
            }
            val store = PreviewStore(fs.getPath("/data"))

            withServer(store, ChapterProvider(queries, probe, fs)) {
                suspend fun getScenes(user: String = "user") = get("/medialink/link/scenes") { bearerAuth(user) }

                // Without pictures the file isn't read at all.
                getScenes().bodyAsText() shouldBe "[]"
                coVerify(exactly = 0) { probe.probeFile(any(), any()) }

                store.prepare(link).writeText("pictures")
                store.finish(link, movie.fileVersion(), isSuccessful = true)
                repeat(2) {
                    json.decodeFromString<List<Scene>>(getScenes().bodyAsText()) shouldBe listOf(
                        Scene("Intro", 0.minutes, "/api/image/previews/link/0.jpg"),
                        Scene("Chapter 2", 5.minutes, "/api/image/previews/link/300000.jpg"),
                    )
                }
                coVerify(exactly = 1) { probe.probeFile(any(), any()) }

                getScenes("child").status shouldBe HttpStatusCode.NotFound
                getScenes("stranger").status shouldBe HttpStatusCode.Forbidden

                movie.writeText("another movie")
                getScenes().bodyAsText() shouldBe "[]"
            }
        }
    })
