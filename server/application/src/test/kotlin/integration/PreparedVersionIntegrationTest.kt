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

import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PrepareVersionsBody
import anystream.models.api.PrepareVersionsResponse
import anystream.models.api.PreparedVersionsResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private const val PATH = "/api/prepared-versions"

class PreparedVersionIntegrationTest :
    FunSpec({
        val quality = VideoQuality(720, 3_000_000)

        suspend fun IntegrationTestScope.read(
            session: String,
            query: String = "",
        ) = client.get("$PATH$query") { withSession(session) }.body<PreparedVersionsResponse>()

        suspend fun IntegrationTestScope.order(
            session: String,
            body: PrepareVersionsBody,
        ) = client.post(PATH) {
            withSession(session)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

        test("versions are ordered, listed and deleted by those who manage the library") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addMovie("movie")
                library.addShow("show", mapOf(1 to 2, 2 to 1))

                client.get(PATH).status shouldBe HttpStatusCode.Unauthorized
                val viewer = signupInvited(admin, "viewer", Permission.ViewCollection)
                client.get(PATH) { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                val body = PrepareVersionsBody(quality, MetadataId("movie"))
                order(viewer, body).status shouldBe HttpStatusCode.Forbidden

                val manager = signupInvited(admin, "manager", Permission.ManageCollection)
                order(manager, body).body<PrepareVersionsResponse>().added shouldBe 1
                order(manager, body).body<PrepareVersionsResponse>().added shouldBe 0
                order(manager, PrepareVersionsBody(quality, MetadataId("show-s1"))).body<PrepareVersionsResponse>().added shouldBe 2

                val all = read(manager)
                all.versions.size shouldBe 3
                all.counts shouldBe mapOf("QUEUED" to 3)
                all.usedBytes shouldBe 0
                all.maxBytes shouldBe 100_000_000_000
                all.qualities shouldContain quality
                all.qualities shouldNotContain VideoQuality(2160, 20_000_000)
                read(manager, "?metadataId=show&state=QUEUED&limit=1").run {
                    total shouldBe 2
                    versions.single().state shouldBe PreparedVersionState.QUEUED
                }
                client.get("$PATH?state=OTHER") { withSession(manager) }.status shouldBe HttpStatusCode.UnprocessableEntity

                val id = read(manager, "?metadataId=movie").versions.single().id
                client.post("$PATH/$id/retry") { withSession(manager) }.status shouldBe HttpStatusCode.NoContent
                client.delete("$PATH/$id") { withSession(manager) }.status shouldBe HttpStatusCode.NoContent
                client.delete("$PATH/$id") { withSession(manager) }.status shouldBe HttpStatusCode.NotFound
                client.post("$PATH/x/retry") { withSession(manager) }.status shouldBe HttpStatusCode.NotFound
                client.delete(PATH) { withSession(manager) }.status shouldBe HttpStatusCode.UnprocessableEntity
                client.delete("$PATH?state=QUEUED&metadataId=movie") { withSession(manager) }.status shouldBe
                    HttpStatusCode.UnprocessableEntity
                read(manager).total shouldBe 2
                client.delete("$PATH?state=QUEUED") { withSession(manager) }.status shouldBe HttpStatusCode.NoContent
                read(manager).versions.shouldBeEmpty()
            }
        }

        test("only what the user hasn't watched of a library is ordered") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val watched = library.addMovie("watched")
                library.addMovie("movie")
                library.addShow("show", mapOf(1 to 1))
                WatchedMediaDao(db).markWatched(currentUserId(admin), watched)

                val body = PrepareVersionsBody(quality, libraryId = library.libraryId(MediaKind.MOVIE))
                order(admin, body).body<PrepareVersionsResponse>().added shouldBe 1
                read(admin).versions.single().metadataId shouldBe MetadataId("movie")
            }
        }

        test("what can't be ordered is refused") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                order(admin, PrepareVersionsBody(quality)).status shouldBe HttpStatusCode.UnprocessableEntity
                order(admin, PrepareVersionsBody(quality, MetadataId("missing"))).status shouldBe HttpStatusCode.NotFound
                order(admin, PrepareVersionsBody(VideoQuality(2160, 1), MetadataId("movie"))).status shouldBe
                    HttpStatusCode.UnprocessableEntity
            }
        }
    })
