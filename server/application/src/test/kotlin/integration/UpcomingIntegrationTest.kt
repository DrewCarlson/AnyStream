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
import anystream.models.api.CalendarFeedResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.UpcomingEpisodesResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class UpcomingIntegrationTest :
    FunSpec({
        test("upcoming episodes are listed and in a calendar that needs no login") {
            integrationTest {
                val admin = signupAdmin()
                val airDate = (Clock.System.now() + 10.days).toLocalDateTime(TimeZone.UTC).date
                TestLibrary(db).addShow("show", mapOf(1 to 2), hasFile = { _, episode -> episode == 1 }, minAge = 16)
                db.execute("UPDATE metadata SET first_available_at = ? WHERE id = 'show-s1e2'", "${airDate}T00:00:00Z")
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val viewerId = currentUserId(viewer)

                suspend fun upcoming(query: String = "") =
                    client
                        .get("/api/new-episodes/upcoming$query") { withSession(viewer) }
                        .body<UpcomingEpisodesResponse>()
                        .episodes
                        .map { it.metadataId.value to it.airDate }

                upcoming() shouldBe emptyList()
                client.put("/api/new-episodes/shows/show") { withSession(viewer) }
                upcoming() shouldBe listOf("show-s1e2" to airDate)
                upcoming("?days=5") shouldBe emptyList()
                val show = client.get("/api/media/show") { withSession(viewer) }.body<MediaLookupResponse>() as TvShowResponse
                show.nextAirDate shouldBe airDate

                val address = "/api/new-episodes/calendar"
                client.get(address) { withSession(viewer) }.body<CalendarFeedResponse>().path shouldBe null
                val first = client
                    .post(address) { withSession(viewer) }
                    .body<CalendarFeedResponse>()
                    .path
                    .shouldNotBeNull()
                client.get(address) { withSession(viewer) }.body<CalendarFeedResponse>().path shouldBe first
                client.get(first).run {
                    status shouldBe HttpStatusCode.OK
                    contentType()!!.withoutParameters() shouldBe ContentType("text", "calendar")
                    bodyAsText() shouldContain "UID:show-s1e2@anystream"
                }
                client.get("/api/calendar/unknown.ics").status shouldBe HttpStatusCode.NotFound

                val second = client
                    .post(address) { withSession(viewer) }
                    .body<CalendarFeedResponse>()
                    .path
                    .shouldNotBeNull()
                second shouldNotBe first
                client.get(first).status shouldBe HttpStatusCode.NotFound

                // The limits apply at once.
                db.execute("INSERT INTO user_access (user_id, max_age, allows_unrated, all_libraries) VALUES (?, 12, 0, 1)", viewerId.value)
                client.get(second).bodyAsText() shouldNotContain "show-s1e2"
                db.execute("DELETE FROM user_access")
                client.get(second).bodyAsText() shouldContain "show-s1e2"
                db.execute("UPDATE user SET disabled = 1 WHERE id = ?", viewerId.value)
                client.get(second).status shouldBe HttpStatusCode.NotFound
                db.execute("UPDATE user SET disabled = 0 WHERE id = ?", viewerId.value)

                client.delete(address) { withSession(viewer) }.status shouldBe HttpStatusCode.NoContent
                client.get(second).status shouldBe HttpStatusCode.NotFound
                client.get(address).status shouldBe HttpStatusCode.Unauthorized
                client.get("/api/new-episodes/upcoming").status shouldBe HttpStatusCode.Unauthorized
            }
        }
    })
