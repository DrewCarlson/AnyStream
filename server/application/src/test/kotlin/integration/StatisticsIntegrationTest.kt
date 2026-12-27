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
import anystream.db.PlaybackHistoryDao
import anystream.db.TestLibrary
import anystream.db.tables.references.MUSIC_LISTEN
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.api.StatsAmount
import anystream.models.api.StatsKind
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPlays
import anystream.models.api.SwitchProfileResponse
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val VIEWS = listOf("options", "overview", "titles", "titles/movie", "plays")
private val SERVER_VIEWS = VIEWS + listOf("people", "playback", "libraries")

class StatisticsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.play(
            session: String,
            minutes: Int,
        ) {
            val movie = MetadataId("movie")
            val file = MediaLinkDao(db).findByMetadataId(movie, ContentAccess.All).single().id
            // The next year in Berlin.
            val startedAt = Instant.parse("2024-12-31T23:30:00Z")
            val state =
                PlaybackState(PlaybackStateId("state"), file, movie, currentUserId(session), 1.minutes, 100.minutes, startedAt, startedAt)
            PlaybackHistoryDao(db).insert(state, startedAt, minutes.minutes)
        }

        suspend fun IntegrationTestScope.request(
            session: String,
            path: String,
            vararg query: Pair<String, String>,
        ) = client.get("/api/$path") {
            withSession(session)
            query.forEach { (name, value) -> parameter(name, value) }
        }

        test("users only get their own statistics, administrators also those of all") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addMovie("movie")
                library.addAlbum("album")
                val anna = signupInvited(admin, "anna", ContentAccess.All)
                val ben = signupInvited(admin, "bert", ContentAccess.All)
                val operator = signupInvited(admin, "operator", Permission.ConfigureSystem)
                play(admin, 5)
                play(anna, 10)
                play(ben, 20)
                db
                    .insertInto(MUSIC_LISTEN)
                    .set(MUSIC_LISTEN.USER_ID, currentUserId(anna))
                    .set(MUSIC_LISTEN.METADATA_ID, MetadataId("album-1"))
                    .set(MUSIC_LISTEN.STARTED_AT, Instant.parse("2025-06-01T12:00:00Z"))
                    .set(MUSIC_LISTEN.LISTENED_MS, 180_000)
                    .execute()

                for ((session, minutes) in listOf(admin to 5, anna to 13, ben to 20)) {
                    request(session, "statistics/overview").body<StatsOverview>().total.time shouldBe minutes.minutes
                    val others = listOf(admin, anna, ben).filter { it != session }.map { currentUserId(it).value }
                    (VIEWS + "review").forEach { view ->
                        val answer = request(session, "statistics/$view")
                        answer.status shouldBe HttpStatusCode.OK
                        others.forEach { answer.bodyAsText() shouldNotContain it }
                    }
                }
                SERVER_VIEWS.forEach { view ->
                    withClue(view) {
                        for (session in listOf(anna, operator)) {
                            request(session, "admin/statistics/$view").status shouldBe HttpStatusCode.Forbidden
                        }
                        client.get("/api/admin/statistics/$view").status shouldBe HttpStatusCode.Unauthorized
                        val answer = request(admin, "admin/statistics/$view")
                        answer.status shouldBe HttpStatusCode.OK
                        // Music is nobody else's business.
                        answer.bodyAsText() shouldNotContain "album"
                        answer.bodyAsText() shouldNotContain "MUSIC"
                    }
                }
                request(admin, "admin/statistics/overview").body<StatsOverview>().total shouldBe StatsAmount(35.minutes, 3, 1)
                val annaId = currentUserId(anna).value
                request(admin, "admin/statistics/overview", "user" to annaId).body<StatsOverview>().total.time shouldBe 10.minutes
                request(admin, "admin/statistics/people").body<StatsPeople>().people.map { it.user.username } shouldBe
                    listOf("bert", "anna", "admin", "operator")

                val profile = createProfile(ben)
                val child = switchProfile(ben, profile).body<SwitchProfileResponse>().token
                request(child, "statistics/overview").body<StatsOverview>().total shouldBe StatsAmount()
            }
        }

        test("the days are those of the time zone, and what isn't understood is refused") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                play(admin, 60)

                suspend fun total(vararg query: Pair<String, String>) =
                    request(admin, "statistics/overview", *query).body<StatsOverview>().total.plays
                val year = arrayOf("from" to "2025-01-01", "to" to "2025-12-31")
                total(*year) shouldBe 0
                total(*year, "zone" to "Europe/Berlin") shouldBe 1
                total(*year, "zone" to "Europe/Berlin", "weekday" to "3", "hour" to "0") shouldBe 1
                total(*year, "zone" to "Europe/Berlin", "weekday" to "3", "hour" to "2") shouldBe 0
                request(admin, "statistics/overview", "from" to "2025-01-01", "to" to "2025-01-01", "zone" to "Europe/Berlin")
                    .body<StatsOverview>()
                    .plays
                    .single()
                    .title shouldBe "movie"

                val wrong = listOf(
                    arrayOf("zone" to "Nowhere/City"),
                    arrayOf("zone" to "SYSTEM"),
                    arrayOf("from" to "2025"),
                    arrayOf("to" to "2025-02-30"),
                    arrayOf("to" to "9999-01-01"),
                    arrayOf("from" to "2025-01-02", "to" to "2025-01-01"),
                    arrayOf("kind" to "GAMES"),
                    arrayOf("kind" to "movies"),
                    arrayOf("method" to "x"),
                    arrayOf("reason" to ""),
                    arrayOf("remote" to "maybe"),
                    arrayOf("weekday" to "1"),
                    arrayOf("weekday" to "8", "hour" to "1"),
                    arrayOf("weekday" to "1", "hour" to "24"),
                    arrayOf("measure" to "x"),
                    arrayOf("unit" to "x"),
                )
                for (query in wrong) {
                    withClue(query.toList()) {
                        request(admin, "statistics/overview", *query).status shouldBe HttpStatusCode.UnprocessableEntity
                        request(admin, "admin/statistics/overview", *query).status shouldBe HttpStatusCode.UnprocessableEntity
                    }
                }
                listOf(
                    "statistics/plays" to ("cursor" to "x"),
                    "statistics/plays" to ("cursor" to "1.99999999999.1"),
                    "statistics/titles" to ("cursor" to "-1"),
                    "statistics/titles" to ("sort" to "x"),
                    "statistics/review" to ("year" to "x"),
                    "statistics/overview" to ("user" to currentUserId(admin).value),
                    "admin/statistics/overview" to ("kind" to "MUSIC"),
                    "admin/statistics/plays" to ("kind" to "AUDIOBOOKS"),
                ).forEach { (path, query) ->
                    withClue("$path $query") { request(admin, path, query).status shouldBe HttpStatusCode.UnprocessableEntity }
                }
                request(admin, "statistics/titles/unknown").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("only the user removes an entry, which is gone everywhere") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val anna = signupInvited(admin, "anna", ContentAccess.All)
                play(anna, 10)
                play(admin, 10)
                val play = request(anna, "statistics/plays").body<StatsPlays>().plays.single()
                play.kind shouldBe StatsKind.MOVIES

                suspend fun delete(
                    session: String,
                    id: String = play.id,
                ) = client.delete("/api/statistics/plays/$id") { withSession(session) }.status
                delete(admin) shouldBe HttpStatusCode.NotFound
                delete(anna, "nonsense") shouldBe HttpStatusCode.NotFound
                delete(anna) shouldBe HttpStatusCode.OK
                delete(anna) shouldBe HttpStatusCode.NotFound
                request(anna, "statistics/plays").body<StatsPlays>().plays.shouldBeEmpty()
                request(admin, "admin/statistics/overview").body<StatsOverview>().total.plays shouldBe 1

                client.delete("/api/history") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                request(admin, "statistics/overview").body<StatsOverview>().run { total.plays to years } shouldBe (0 to emptyList())
                request(admin, "statistics/overview", "from" to "2024-12-31", "to" to "2024-12-31")
                    .body<StatsOverview>()
                    .from shouldBe LocalDate(2024, 12, 31)
            }
        }
    })
