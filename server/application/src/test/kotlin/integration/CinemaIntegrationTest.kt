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

import anystream.config.getPath
import anystream.db.TestLibrary
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.CinemaMode
import anystream.models.api.CinemaProgram
import anystream.models.api.SettingUpdateRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

class CinemaIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.findVideos(
            session: String,
            mediaLinkId: MediaLinkId,
            startsOver: Boolean = false,
        ) = client
            .get("/api/cinema/program/$mediaLinkId") {
                withSession(session)
                if (startsOver) parameter("startsOver", true)
            }.body<CinemaProgram>()
            .videos

        suspend fun IntegrationTestScope.turnOn(session: String) =
            client.put("/api/cinema") {
                withSession(session)
                contentType(ContentType.Application.Json)
                setBody(CinemaMode(isOn = true))
            }

        suspend fun IntegrationTestScope.setFolder(
            session: String,
            folder: String,
        ) = client
            .put("/api/settings/cinema.pre_roll_folder") {
                withSession(session)
                contentType(ContentType.Application.Json)
                setBody(SettingUpdateRequest(folder))
            }.status

        test("trailers and the video of the administrator play before a movie from the beginning") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val movie = library.addMovie("movie", hasFile = false)
                val file = library.addFile(movie)
                val trailer = library.addExtra(library.addMovie("other"))
                library.addShow("show", mapOf(1 to 1))
                val episode = library.addFile(MetadataId("show-s1e1"), MetadataId("show"))
                getPath("/pre-roll").createDirectories().resolve("welcome.mp4").createFile()
                setFolder(admin, "/missing") shouldBe HttpStatusCode.BadRequest
                setFolder(admin, "/pre-roll") shouldBe HttpStatusCode.OK

                client.get("/api/cinema") { withSession(admin) }.body<CinemaMode>().isOn shouldBe false
                findVideos(admin, file).shouldBeEmpty()
                turnOn(admin).body<CinemaMode>().isOn shouldBe true

                val videos = findVideos(admin, file)
                videos.map { it.movieTitle } shouldBe listOf("other", null)
                videos.first().mediaLinkId shouldBe trailer
                findVideos(admin, episode).shouldBeEmpty()
                findVideos(admin, trailer).shouldBeEmpty()
                findVideos(admin, MediaLinkId("unknown")).shouldBeEmpty()

                library.addPosition(currentUserId(admin), movie)
                findVideos(admin, file).shouldBeEmpty()
                findVideos(admin, file, startsOver = true) shouldBe videos
            }
        }

        test("children don't see trailers of other movies") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val file = library.addFile(library.addMovie("movie", hasFile = false, minAge = 6))
                val adultFile = library.addFile(library.addMovie("horror", hasFile = false, minAge = 18))
                library.addExtra(MetadataId("horror"))
                library.addExtra(library.addMovie("family", minAge = 6))
                val child = signupInvited(admin, "child", ContentAccess(maxAge = 12))
                turnOn(child).status shouldBe HttpStatusCode.OK
                findVideos(child, file).map { it.movieTitle } shouldBe listOf("family")
                findVideos(child, adultFile).shouldBeEmpty()
            }
        }

        test("the mode needs a login and a valid body") {
            integrationTest {
                client.get("/api/cinema").status shouldBe HttpStatusCode.Unauthorized
                val admin = signupAdmin()
                client
                    .put("/api/cinema") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody("{")
                    }.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }
    })
