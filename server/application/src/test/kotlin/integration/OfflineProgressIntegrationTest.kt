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

import anystream.db.AudiobookDao
import anystream.db.MediaLinkDao
import anystream.db.PlaybackHistoryDao
import anystream.db.PlaybackStatesDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadChecksRequest
import anystream.models.api.MAX_DOWNLOAD_ITEMS
import anystream.models.api.PlaybackProgress
import anystream.models.api.PlaybackProgressRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class OfflineProgressIntegrationTest :
    FunSpec({
        val movie = MetadataId("movie")
        val now = Instant.fromEpochSeconds(Clock.System.now().epochSeconds)

        class Scope(
            val server: IntegrationTestScope,
            val session: String,
            val user: UserId,
            val file: MediaLinkId,
            val library: TestLibrary,
        ) {
            val positions = PlaybackStatesDao(server.db)

            fun entry(
                position: Duration,
                updatedAt: Instant,
                startedAt: Instant = updatedAt - 30.minutes,
                watched: Duration = 20.minutes,
                file: MediaLinkId = this.file,
            ) = PlaybackProgress(file, startedAt, updatedAt, position, 100.minutes, watched)

            suspend fun post(
                vararg entries: PlaybackProgress,
                user: UserId = this.user,
                sentAt: Instant = Clock.System.now(),
                session: String = this.session,
            ) = server.client
                .post("/api/stream/progress") {
                    with(server) { withSession(session) }
                    contentType(ContentType.Application.Json)
                    setBody(PlaybackProgressRequest(user, sentAt, entries.toList()))
                }.status

            suspend fun send(
                vararg entries: PlaybackProgress,
                sentAt: Instant = Clock.System.now(),
            ) {
                post(*entries, sentAt = sentAt) shouldBe HttpStatusCode.NoContent
            }

            suspend fun position() = positions.findByMediaLinkIds(user, listOf(file)).also { check(it.size < 2) }.singleOrNull()

            suspend fun history() = PlaybackHistoryDao(server.db).find(user, ContentAccess.All, limit = 50).entries

            suspend fun watchedAt() = WatchedMediaDao(server.db).findWatchedAt(user, listOf(movie))[movie]
        }

        fun offlineTest(block: suspend Scope.() -> Unit) =
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addMovie(movie.value)
                val file = MediaLinkDao(db).findByMetadataId(movie, ContentAccess.All).single().id
                Scope(this, admin, currentUserId(admin), file, library).block()
            }

        test("the same entry changes nothing when it is sent again") {
            offlineTest {
                val entry = entry(40.minutes, now - 1.days)
                repeat(2) { send(entry) }
                send(entry, entry)
                position()!!.position shouldBe 40.minutes
                history().single().watched shouldBe 20.minutes

                // Also when the position was removed or the title was finished since.
                server.client.delete("/api/media/movie/progress") { with(server) { withSession(session) } }.status shouldBe
                    HttpStatusCode.NoContent
                server.client.delete("/api/history") { with(server) { withSession(session) } }
                send(entry)
                position().shouldBeNull()
                history().shouldBeEmpty()
            }
        }

        test("an entry that grows stays one") {
            offlineTest {
                val startedAt = now - 5.hours
                send(entry(0.minutes, startedAt, startedAt, watched = 0.minutes))
                history().shouldBeEmpty()
                send(entry(40.minutes, now - 4.hours, startedAt, 40.minutes))
                send(entry(50.minutes, now - 3.hours, startedAt, 50.minutes))
                // This was sent before and arrives late.
                send(entry(40.minutes, now - 4.hours, startedAt, 40.minutes))
                position()!!.position shouldBe 50.minutes
                history().single().watched shouldBe 50.minutes

                PlaybackHistoryDao(server.db).delete(user, history().single().id)
                send(entry(60.minutes, now - 2.hours, startedAt, 60.minutes))
                position()!!.position shouldBe 60.minutes
                history().shouldBeEmpty()
            }
        }

        test("only the latest position counts, wherever it comes from") {
            offlineTest {
                library.addPosition(user, movie, 70.minutes, now - 1.hours)
                send(entry(40.minutes, now - 2.hours))
                position()!!.position shouldBe 70.minutes
                history().size shouldBe 1

                val id = position()!!.id
                send(entry(20.minutes, now - 10.minutes), entry(30.minutes, now - 20.minutes, startedAt = now - 25.minutes))
                position()!!.run { this.id to position } shouldBe (id to 20.minutes)
                (position()!!.updatedAt < now - 5.minutes) shouldBe true
            }
        }

        test("what was watched to the end is marked, unless the user has decided something else later") {
            offlineTest {
                library.addPosition(user, movie, 30.minutes, now - 1.days)
                send(entry(95.minutes, now - 2.hours))
                position().shouldBeNull()
                watchedAt().shouldNotBeNull()
                history().single().isComplete shouldBe true
                // An older position of another device.
                send(entry(50.minutes, now - 3.hours))
                position().shouldBeNull()

                server.client.delete("/api/media/movie/watched") { with(server) { withSession(session) } }.status shouldBe
                    HttpStatusCode.NoContent
                send(entry(96.minutes, now - 1.hours))
                watchedAt().shouldBeNull()
                send(entry(50.minutes, now - 1.hours, startedAt = now - 90.minutes))
                position().shouldBeNull()
            }
        }

        test("a position is newer than an older mark") {
            offlineTest {
                server.client.put("/api/media/movie/watched") { with(server) { withSession(session) } }.status shouldBe
                    HttpStatusCode.NoContent
                send(entry(20.minutes, Clock.System.now() + 1.seconds), sentAt = Clock.System.now())
                position()!!.position shouldBe 20.minutes
                watchedAt().shouldNotBeNull()
            }
        }

        test("a clock that is wrong moves nothing into the future or past") {
            offlineTest {
                library.addPosition(user, movie, 70.minutes, now - 1.hours)
                val wrongNow = now + 1000.days
                // Two hours ago for the device.
                send(entry(40.minutes, wrongNow - 2.hours), sentAt = wrongNow)
                position()!!.position shouldBe 70.minutes
                send(entry(20.minutes, wrongNow), sentAt = wrongNow)
                position()!!.position shouldBe 20.minutes
                send(entry(30.minutes, now + 1000.days, startedAt = now + 999.days), sentAt = now)
                (position()!!.updatedAt <= Clock.System.now()) shouldBe true
            }
        }

        test("entries of others, of hidden and of unknown files are not used") {
            offlineTest {
                library.addMovie("hidden", minAge = 18)
                val hidden = MediaLinkDao(server.db).findByMetadataId(MetadataId("hidden"), ContentAccess.All).single().id
                val viewer = server.signupInvited(session, "viewer", ContentAccess(maxAge = 12, allowsUnrated = true))
                val viewerId = server.currentUserId(viewer)

                post(entry(40.minutes, now), session = viewer) shouldBe HttpStatusCode.Conflict
                positions.findByMediaLinkIds(viewerId, listOf(file, hidden)).shouldBeEmpty()

                val entries =
                    arrayOf(
                        entry(40.minutes, now, file = hidden),
                        entry(40.minutes, now, file = MediaLinkId("gone")),
                        entry(40.minutes, now),
                    )
                post(*entries, user = viewerId, session = viewer) shouldBe HttpStatusCode.NoContent
                positions.findByMediaLinkIds(viewerId, listOf(file, hidden)).single().mediaLinkId shouldBe file

                val checks = server.client
                    .post("/api/downloads/check") {
                        with(server) { withSession(viewer) }
                        contentType(ContentType.Application.Json)
                        setBody(DownloadChecksRequest(viewerId, listOf(hidden, MediaLinkId("gone"), file)))
                    }.body<List<DownloadCheck>>()
                checks.map { it.isAllowed } shouldBe listOf(false, false, true)
                checks.map { it.playbackState?.position } shouldBe listOf(null, null, 40.minutes)
            }
        }

        test("the position in an audiobook counts for all of its files and never replaces a newer one") {
            offlineTest {
                val book = library.addAudiobook("book", files = 2)
                val dao = AudiobookDao(server.db, TagsDao(server.db), MediaLinkDao(server.db))

                suspend fun content() = dao.find(book, ContentAccess.All, user)!!
                val (first, second) = content().parts.map { it.mediaLinkId }

                fun listened(
                    file: MediaLinkId,
                    position: Duration,
                    updatedAt: Instant,
                ) = entry(position, updatedAt, file = file).copy(runtime = 60.minutes)

                // Nobody has started it yet.
                send(listened(first, 5.seconds, now - 5.hours))
                content().book.progress.shouldBeNull()

                val played = arrayOf(listened(second, 5.seconds, now - 3.hours), listened(first, 60.minutes, now - 4.hours))
                repeat(2) {
                    send(*played)
                    content().book.progress!!.position shouldBe 60.minutes + 5.seconds
                }
                send(listened(first, 10.minutes, now - 4.hours))
                content().book.progress!!.position shouldBe 60.minutes + 5.seconds
                history().shouldBeEmpty()

                // The user has decided something else on another device.
                dao.setFinished(user, book, isFinished = false)
                send(listened(second, 30.minutes, now - 2.hours))
                content().book.progress.shouldBeNull()
            }
        }

        test("invalid entries don't stop the others") {
            offlineTest {
                send(
                    entry(40.minutes, now, startedAt = now + 1.hours),
                    entry(Duration.INFINITE, now - 1.hours),
                    entry(500.minutes, now - 2.hours).copy(runtime = Duration.ZERO),
                    entry(40.minutes, now - 3.hours, watched = 90.minutes),
                )
                position()!!.position shouldBe 40.minutes
                history().single().watched shouldBe 30.minutes
                post(*Array(MAX_DOWNLOAD_ITEMS + 1) { entry(1.minutes, now) }) shouldBe HttpStatusCode.UnprocessableEntity
            }
        }
    })
