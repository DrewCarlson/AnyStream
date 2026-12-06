/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.api.MediaLookupResponse
import anystream.models.api.NewEpisodesCount
import anystream.models.api.NewEpisodesResponse
import anystream.models.api.NewEpisodesSettings
import anystream.models.api.SeenEpisodesBody
import anystream.models.api.TvShowResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class NewEpisodesIntegrationTest :
    FunSpec({
        test("followed shows have new episodes until these were seen") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addShow("show", mapOf(1 to 2))
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)

                suspend fun read() = client.get("/api/new-episodes") { withSession(viewer) }.body<NewEpisodesResponse>()

                suspend fun count() = client.get("/api/new-episodes/count") { withSession(viewer) }.body<NewEpisodesCount>().count

                suspend fun isFollowing(): Boolean? {
                    val response = client.get("/api/media/show") { withSession(viewer) }.body<MediaLookupResponse>()
                    return (response as TvShowResponse).isFollowing
                }

                suspend fun change(
                    path: String,
                    body: Any,
                ) = client
                    .put("/api/new-episodes/$path") {
                        withSession(viewer)
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }.status

                isFollowing() shouldBe false
                client.put("/api/new-episodes/shows/show") { withSession(viewer) }.status shouldBe HttpStatusCode.NoContent
                client.put("/api/new-episodes/shows/unknown") { withSession(viewer) }.status shouldBe HttpStatusCode.NotFound
                isFollowing() shouldBe true
                read() shouldBe NewEpisodesResponse()

                db.execute("UPDATE show_follow SET since_at = 0")
                db.execute("UPDATE media_link SET first_ready_at = ?", System.currentTimeMillis())
                val episodes = read().episodes
                episodes.map { it.metadataId to it.isNew } shouldBe
                    listOf(MetadataId("show-s1e2") to true, MetadataId("show-s1e1") to true)
                count() shouldBe 2
                change("seen", SeenEpisodesBody(episodes.first().arrivedAt)) shouldBe HttpStatusCode.NoContent
                count() shouldBe 0
                read().episodes.map { it.isNew } shouldBe listOf(false, false)

                change("seen", "[]") shouldBe HttpStatusCode.UnprocessableEntity
                change("settings", "[]") shouldBe HttpStatusCode.UnprocessableEntity
                change("settings", NewEpisodesSettings(followsWatched = false)) shouldBe HttpStatusCode.NoContent
                read().followsWatched shouldBe false
                read().episodes shouldHaveSize 2
                client.delete("/api/new-episodes/shows/show") { withSession(viewer) }.status shouldBe HttpStatusCode.NoContent
                isFollowing() shouldBe false
                read().episodes shouldHaveSize 0

                client.get("/api/new-episodes").status shouldBe HttpStatusCode.Unauthorized
            }
        }
    })
