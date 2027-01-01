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
package anystream.db

import anystream.db.tables.references.METADATA
import anystream.db.tables.references.SCROBBLE
import anystream.db.tables.references.USER
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.ScrobbleService
import anystream.models.api.ScrobbleService.LASTFM
import anystream.models.api.ScrobbleService.LISTENBRAINZ
import anystream.models.api.ScrobbleService.TRAKT
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ScrobbleDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ ScrobbleDao(db) })
        val watched by bindForTest({ WatchedMediaDao(db) })
        val listens by bindForTest({ MusicListenDao(db, MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db))) })
        val now = Instant.parse("2026-06-01T20:00:00Z")

        suspend fun account(
            user: UserId,
            service: ScrobbleService,
        ) = dao.findAccounts(user).single { it.service == service }

        suspend fun waiting(
            user: UserId,
            service: ScrobbleService,
        ) = dao.findWaiting(account(user, service), 100)

        test("a video that was finished waits for the user who has connected an account") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            val movie = library.addMovie("movie")
            library.addShow("show", mapOf(1 to 2))
            db
                .update(METADATA)
                .set(METADATA.TMDB_ID, 7)
                .where(METADATA.ID.`in`(movie, MetadataId("show")))
                .execute()
            dao.connect(user, TRAKT, "Lea", "secret")
            dao.connect(user, LASTFM, "Lea", "secret")
            listOf(user, other).forEach { watched.markWatched(it, movie, now) }
            // Somebody only returned for the credits.
            watched.markWatched(user, movie, now + 30.minutes)
            watched.markWatched(user, MetadataId("show-s1e2"), now + 1.hours)
            watched.markWatched(user, movie, now + 2.days)

            waiting(user, TRAKT).map { it.title to it.playedAt } shouldBe listOf(
                ScrobbleTitle.Movie("movie", tmdbId = 7) to now,
                ScrobbleTitle.Episode(ScrobbleTitle.Movie("show", tmdbId = 7), season = 1, number = 2) to now + 1.hours,
                ScrobbleTitle.Movie("movie", tmdbId = 7) to now + 2.days,
            )
            waiting(user, LASTFM).shouldBeEmpty()
            dao.countWaiting(user) shouldBe mapOf(TRAKT to 3)
            dao.countWaiting(other) shouldBe emptyMap()
        }

        test("marking titles only adds those that are new, and removing the marks takes them back") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 3))
            val episodes = (1..3).map { MetadataId("show-s1e$it") }
            watched.markWatched(user, episodes[0], now - 1.days)
            dao.connect(user, TRAKT, "Lea", "secret")
            watched.setWatched(user, episodes, isWatched = true)
            waiting(user, TRAKT).map { (it.title as ScrobbleTitle.Episode).number } shouldBe listOf(2, 3)
            watched.setWatched(user, episodes.takeLast(1), isWatched = false)
            waiting(user, TRAKT).map { (it.title as ScrobbleTitle.Episode).number } shouldBe listOf(2)
        }

        test("episodes are sent with their default number") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 1))
            db.execute("UPDATE metadata SET remote_id = 'wire:tv:1-3-4' WHERE id = 'show-s1e1'")
            dao.connect(user, TRAKT, "Lea", "secret")
            watched.markWatched(user, MetadataId("show-s1e1"), now)
            waiting(user, TRAKT).single().title shouldBe ScrobbleTitle.Episode(ScrobbleTitle.Movie("show"), season = 3, number = 4)

            // Nobody knows the default number of one that only a file tells.
            library.addShow("other", mapOf(1 to 1))
            db.execute("INSERT INTO show_order (metadata_id, applied_order) VALUES ('other', 'dvd')")
            watched.markWatched(user, MetadataId("other-s1e1"), now)
            waiting(user, TRAKT).size shouldBe 1
        }

        test("a listen waits once for each service for music") {
            val user = library.addUser("user")
            library.addAlbum("album", artist = "artist")
            val file = MediaLinkDao(db).findByMetadataId(MetadataId("album-1"), ContentAccess.All).single().id
            listOf(LASTFM, LISTENBRAINZ, TRAKT).forEach { dao.connect(user, it, "Lea", "secret") }
            val id = listens.insert(user, file, now, 2.minutes)
            listens.update(id!!, 3.minutes)

            val track = ScrobbleTitle.Track("album-1", "artist", "album", "artist", number = 1, duration = 3.minutes)
            listOf(LASTFM, LISTENBRAINZ).forEach { service ->
                waiting(user, service).single().run {
                    title shouldBe track
                    playedAt shouldBe now
                }
            }
            waiting(user, TRAKT).shouldBeEmpty()
            db.deleteFrom(METADATA).where(METADATA.ID.eq(MetadataId("album-1"))).execute()
            waiting(user, LASTFM) shouldHaveSize 1
        }

        test("an account is due again after its waiting time, and never when it was rejected") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            dao.connect(user, TRAKT, "Lea", "secret")
            dao.findDue(now).shouldBeEmpty()
            watched.markWatched(user, movie, now)
            dao.saveResult(account(user, TRAKT), "down", retryAt = now + 1.hours)
            account(user, TRAKT).failures shouldBe 1
            dao.findDue(now).shouldBeEmpty()
            val due = dao.findDue(now + 2.hours).single()
            dao.saveResult(due, "rejected", isRejected = true)
            dao.findDue(now + 2.hours).shouldBeEmpty()

            dao.connect(user, TRAKT, "Lea", "new")
            // Of the connection from before.
            dao.saveResult(due, "rejected", isRejected = true)
            dao.updateCredentials(due, "old") shouldBe false
            account(user, TRAKT).run {
                credentials shouldBe "new"
                isRejected shouldBe false
                failures shouldBe 0
                problem.shouldBeNull()
            }
            dao.findDue(now) shouldHaveSize 1
        }

        test("what waits is only kept for the same account") {
            val user = library.addUser("user")
            library.addAlbum("album", artist = "artist")
            val file = MediaLinkDao(db).findByMetadataId(MetadataId("album-1"), ContentAccess.All).single().id
            dao.connect(user, LISTENBRAINZ, "Lea", "secret")
            listens.insert(user, file, now, 2.minutes)
            dao.connect(user, TRAKT, "Lea", "secret")
            watched.markWatched(user, library.addMovie("first"), now)
            val former = account(user, TRAKT)
            dao.saveResult(former, "rejected", isRejected = true)
            watched.markWatched(user, library.addMovie("second"), now + 1.hours)

            dao.connect(user, TRAKT, "lea", "new")
            waiting(user, TRAKT) shouldHaveSize 2
            // It would be sent with the credentials from before.
            dao.findWaiting(former, 100).shouldBeEmpty()

            dao.connect(user, TRAKT, "Tom", "other")
            waiting(user, TRAKT).shouldBeEmpty()
            watched.markWatched(user, library.addMovie("third"), now + 2.hours)
            waiting(user, TRAKT) shouldHaveSize 1
            waiting(user, LISTENBRAINZ) shouldHaveSize 1
        }

        test("clearing the listening history also removes the listens that wait") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            library.addAlbum("album", artist = "artist")
            val file = MediaLinkDao(db).findByMetadataId(MetadataId("album-1"), ContentAccess.All).single().id
            dao.connect(user, LASTFM, "Lea", "secret")
            dao.connect(user, TRAKT, "Lea", "secret")
            dao.connect(other, LASTFM, "Tom", "secret")
            listOf(user, other).forEach { listens.insert(it, file, now, 2.minutes) }
            watched.markWatched(user, library.addMovie("movie"), now)

            listens.deleteAll(user)
            dao.countWaiting(user) shouldBe mapOf(TRAKT to 1)
            dao.countWaiting(other) shouldBe mapOf(LASTFM to 1)
        }

        test("nothing stays of accounts and users that are gone") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            dao.connect(user, TRAKT, "Lea", "secret")
            watched.markWatched(user, movie, now)
            dao.disconnect(user, TRAKT)
            db.fetchCount(SCROBBLE) shouldBe 0

            dao.connect(user, TRAKT, "Lea", "secret")
            watched.markWatched(user, movie, now + 1.days)
            db.fetchCount(SCROBBLE) shouldBe 1
            db.deleteFrom(USER).where(USER.ID.eq(user)).execute()
            db.fetchCount(SCROBBLE) shouldBe 0
        }
    })
