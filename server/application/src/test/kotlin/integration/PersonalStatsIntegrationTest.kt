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

import anystream.db.MediaLinkDao
import anystream.db.PlaybackHistoryDao
import anystream.db.TestLibrary
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.api.PersonalStats
import anystream.models.api.SwitchProfileResponse
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class PersonalStatsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.play(
            session: String,
            watched: Duration,
        ) {
            val movie = MetadataId("movie")
            val file = MediaLinkDao(db).findByMetadataId(movie, ContentAccess.All).single().id
            // The next year in Berlin.
            val startedAt = Instant.parse("2024-12-31T23:30:00Z")
            val state =
                PlaybackState(PlaybackStateId("state"), file, movie, currentUserId(session), 1.minutes, 100.minutes, startedAt, startedAt)
            PlaybackHistoryDao(db).insert(state, startedAt, watched)
        }

        suspend fun IntegrationTestScope.request(
            session: String,
            vararg query: Pair<String, String>,
        ) = client.get("/api/history/stats") {
            withSession(session)
            query.forEach { (name, value) -> parameter(name, value) }
        }

        suspend fun IntegrationTestScope.read(
            session: String,
            vararg query: Pair<String, String>,
        ) = request(session, *query).body<PersonalStats>()

        test("the days are those of the time zone") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                play(admin, 1.hours)

                read(admin).longestDay?.date shouldBe LocalDate(2024, 12, 31)
                val year = arrayOf("from" to "2025-01-01", "to" to "2025-12-31")
                read(admin, *year).run { watched to years } shouldBe (Duration.ZERO to listOf(2024))
                read(admin, *year, "zone" to "Europe/Berlin").run { watched to years } shouldBe (1.hours to listOf(2025))

                listOf(
                    arrayOf("zone" to "Nowhere/City"),
                    arrayOf("zone" to "SYSTEM"),
                    arrayOf("zone" to ""),
                    arrayOf("from" to "2025"),
                    arrayOf("to" to "2025-02-30"),
                    arrayOf("from" to "x", "to" to "2025-01-01"),
                    arrayOf("from" to "2025-01-02", "to" to "2025-01-01"),
                ).forEach { query ->
                    withClue(query.toList()) { request(admin, *query).status shouldBe HttpStatusCode.UnprocessableEntity }
                }
            }
        }

        test("everyone only sees their own statistics, also the profiles of a household") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                play(admin, 5.hours)
                play(viewer, 1.hours)

                client.get("/api/history/stats").status shouldBe HttpStatusCode.Unauthorized
                read(admin).watched shouldBe 5.hours
                read(viewer).watched shouldBe 1.hours
                val profile = createProfile(viewer)
                val session = switchProfile(viewer, profile).body<SwitchProfileResponse>().token
                read(session) shouldBe PersonalStats(
                    weekdays = List(7) { Duration.ZERO },
                    hours = List(24) { Duration.ZERO },
                )
            }
        }
    })
