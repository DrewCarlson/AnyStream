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
import anystream.models.UserId
import anystream.models.api.HistoryResponse
import anystream.models.api.PlaybackStats
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class HistoryIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.play(
            user: UserId,
            startedAt: Instant = Clock.System.now(),
        ) {
            val movie = MetadataId("movie")
            val file = MediaLinkDao(db).findByMetadataId(movie, ContentAccess.All).single().id
            val state = PlaybackState(PlaybackStateId("state"), file, movie, user, 1.minutes, 100.minutes, startedAt, startedAt)
            PlaybackHistoryDao(db).insert(state, startedAt, watched = 10.minutes)
        }

        suspend fun IntegrationTestScope.read(
            session: String,
            query: String = "",
        ) = client.get("/api/history$query") { withSession(session) }.body<HistoryResponse>()

        test("users only see and delete their own history") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                repeat(2) { play(currentUserId(admin)) }
                play(currentUserId(viewer))

                client.get("/api/history").status shouldBe HttpStatusCode.Unauthorized
                read(admin).entries shouldHaveSize 2
                val own = read(viewer).entries.single()
                val foreign = read(admin).entries.first()

                suspend fun delete(path: String) = client.delete("/api/history$path") { withSession(viewer) }.status
                delete("/${foreign.id}") shouldBe HttpStatusCode.NotFound
                delete("/unknown") shouldBe HttpStatusCode.NotFound
                delete("/${own.id}") shouldBe HttpStatusCode.OK
                read(viewer).entries.shouldBeEmpty()
                play(currentUserId(viewer))
                delete("") shouldBe HttpStatusCode.OK
                read(viewer).entries.shouldBeEmpty()
                read(admin).entries shouldHaveSize 2
            }
        }

        test("the history is read in pages") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                repeat(51) { play(currentUserId(admin)) }
                val first = read(admin)
                first.entries shouldHaveSize 50
                val second = read(admin, "?cursor=${first.nextCursor}")
                second.nextCursor.shouldBeNull()
                (first.entries + second.entries).map { it.id }.distinct() shouldHaveSize 51
                client.get("/api/history?cursor=x") { withSession(admin) }.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }

        test("only administrators see the statistics of everyone") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                play(currentUserId(viewer))
                play(currentUserId(viewer), Clock.System.now() - 10.days)

                suspend fun request(
                    session: String,
                    query: String = "",
                ) = client.get("/api/admin/playback-stats$query") { withSession(session) }
                request(viewer).status shouldBe HttpStatusCode.Forbidden
                request(admin).body<PlaybackStats>().run {
                    plays shouldBe 2
                    users.single().user.username shouldBe "viewer"
                    titles.single().title shouldBe "movie"
                }
                request(admin, "?days=7").body<PlaybackStats>().watched shouldBe 10.minutes
                listOf("0", "x", "99999").forEach { request(admin, "?days=$it").status shouldBe HttpStatusCode.UnprocessableEntity }
            }
        }
    })
