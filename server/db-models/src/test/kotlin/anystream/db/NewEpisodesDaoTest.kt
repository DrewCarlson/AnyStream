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
package anystream.db

import anystream.db.tables.references.METADATA
import anystream.db.tables.references.NEW_EPISODES_STATE
import anystream.db.tables.references.SHOW_FOLLOW
import anystream.db.tables.references.USER
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.conf.ParamType
import org.jooq.impl.DSL
import org.jooq.impl.DefaultExecuteListenerProvider
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class NewEpisodesDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val newEpisodes by bindForTest({ NewEpisodesDao(db) })
        val watched by bindForTest({ WatchedMediaDao(db) })
        val now = Clock.System.now()

        fun setArrival(
            file: MediaLinkId,
            arrivedAt: Instant,
        ) = db.execute("UPDATE media_link SET first_ready_at = ? WHERE id = ?", arrivedAt.toEpochMilliseconds(), file.value)

        suspend fun arrive(
            episode: String,
            arrivedAt: Instant,
        ) = MediaLinkDao(db).findByMetadataId(MetadataId(episode), ContentAccess.All).forEach { setArrival(it.id, arrivedAt) }

        /** As if it had been followed for some time. */
        fun setStart(since: Instant) = db.execute("UPDATE show_follow SET since_at = ?", since.toEpochMilliseconds())

        suspend fun episodes(
            user: UserId,
            access: ContentAccess = ContentAccess.All,
        ) = newEpisodes.find(user, access, now).episodes.map { it.metadataId.value to it.isNew }

        suspend fun count(
            user: UserId,
            access: ContentAccess = ContentAccess.All,
        ) = newEpisodes.countUnseen(user, access, now)

        test("what arrived since a show is followed is new until the user looked") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            val show = library.addShow("show", mapOf(1 to 4))
            library.addShow("unknown", mapOf(1 to 1))
            newEpisodes.setFollowing(user, show, true, ContentAccess.All) shouldBe true
            setStart(now - 5.days)
            arrive("show-s1e1", now - 6.days)
            arrive("show-s1e2", now - 3.days)
            arrive("show-s1e3", now - 2.days)
            arrive("unknown-s1e1", now - 1.days)

            episodes(user) shouldBe listOf("show-s1e3" to true, "show-s1e2" to true)
            count(user) shouldBe 2
            count(other) shouldBe 0
            newEpisodes.find(user, ContentAccess.All, now).episodes.first().run {
                listOf(title, showId, showTitle, season, episode) shouldBe listOf("show-s1e3", show, "show", 1, 3)
                arrivedAt shouldBe Instant.fromEpochMilliseconds((now - 2.days).toEpochMilliseconds())
                newEpisodes.markSeen(user, arrivedAt)
            }
            episodes(user) shouldBe listOf("show-s1e3" to false, "show-s1e2" to false)

            // Another device shows an older list.
            newEpisodes.markSeen(user, now - 3.days)
            count(user) shouldBe 0
            arrive("show-s1e4", now - 1.hours)
            count(user) shouldBe 1
            // Never more than now, whatever a device sends.
            newEpisodes.markSeen(user, now + 1000.days)
            arrive("show-s1e4", Clock.System.now() + 1.days)
            count(user) shouldBe 1
        }

        test("a show is followed after watching an episode, unless the user doesn't want that") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 2))
            watched.setWatched(user, listOf(MetadataId("show-s1e1"), library.addMovie("movie")), isWatched = true)
            newEpisodes.isFollowing(user, show) shouldBe true
            db.fetchCount(SHOW_FOLLOW) shouldBe 1
            setStart(now - 5.days)
            listOf("show-s1e1", "show-s1e2").forEach { arrive(it, now - 1.days) }
            // The other one was watched.
            episodes(user) shouldBe listOf("show-s1e2" to true)

            newEpisodes.setFollowsWatched(user, false)
            newEpisodes.isFollowing(user, show) shouldBe false
            episodes(user).shouldBeEmpty()
            newEpisodes.find(user, ContentAccess.All, now).followsWatched shouldBe false
            newEpisodes.setFollowing(user, show, true, ContentAccess.All)
            newEpisodes.isFollowing(user, show) shouldBe true
            // Only from now on.
            episodes(user).shouldBeEmpty()

            newEpisodes.setFollowsWatched(user, true)
            newEpisodes.setFollowing(user, show, false, ContentAccess.All)
            watched.markWatched(user, MetadataId("show-s1e2"))
            newEpisodes.isFollowing(user, show) shouldBe false
        }

        test("following a watched show keeps what is new") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 2))
            watched.markWatched(user, MetadataId("show-s1e1"))
            setStart(now - 5.days)
            arrive("show-s1e2", now - 1.days)
            newEpisodes.setFollowing(user, show, true, ContentAccess.All)
            count(user) shouldBe 1
        }

        test("another version, a trailer and a missing file are no new episodes, but each episode in a file is") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 5), hasFile = { _, episode -> episode <= 2 })
            newEpisodes.setFollowing(user, show, true, ContentAccess.All)
            setStart(now - 5.days)
            arrive("show-s1e1", now - 20.days)
            setArrival(library.addFile(MetadataId("show-s1e1"), show), now - 1.days)
            setArrival(library.addExtra(show), now - 1.days)
            arrive("show-s1e2", now - 1.days)
            db.execute("UPDATE media_link SET missing_since = 1 WHERE metadata_id = 'show-s1e2'")
            setArrival(library.addFile(listOf(MetadataId("show-s1e3"), MetadataId("show-s1e4")), show), now - 1.days)

            episodes(user) shouldBe listOf("show-s1e4" to true, "show-s1e3" to true)
            count(user) shouldBe 2
        }

        test("old arrivals are left out") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 1))
            newEpisodes.setFollowing(user, show, true, ContentAccess.All)
            setStart(now - 100.days)
            arrive("show-s1e1", now - 40.days)
            episodes(user).shouldBeEmpty()
            count(user) shouldBe 0
        }

        test("users only follow and see shows that they can watch") {
            val user = library.addUser("user")
            val show = library.addShow("adults", mapOf(1 to 1), minAge = 18)
            val access = ContentAccess(maxAge = 12)
            newEpisodes.setFollowing(user, show, true, access) shouldBe false
            listOf("unknown", "adults-s1", "adults-s1e1").forEach {
                newEpisodes.setFollowing(user, MetadataId(it), true, ContentAccess.All) shouldBe false
            }
            newEpisodes.setFollowing(user, show, true, ContentAccess.All) shouldBe true
            setStart(now - 5.days)
            arrive("adults-s1e1", now - 1.days)
            count(user) shouldBe 1
            count(user, access) shouldBe 0
            episodes(user, access).shouldBeEmpty()
        }

        test("the episodes in new files are looked up, however many others there are") {
            val user = library.addUser("user")
            val queries = mutableListOf<String>()
            val listener = object : ExecuteListener {
                override fun executeStart(context: ExecuteContext) {
                    context.query()?.let { queries += it.getSQL(ParamType.INLINED) }
                }
            }
            val listening = NewEpisodesDao(DSL.using(db.configuration().deriveAppending(DefaultExecuteListenerProvider(listener))))
            listening.find(user, ContentAccess.All, now)
            listening.countUnseen(user, ContentAccess.All, now)
            queries.filter { "show_follow" in it } shouldHaveSize 2
            val steps = queries.flatMap { db.fetch("EXPLAIN QUERY PLAN $it").map { step -> step.get("detail", String::class.java) } }
            steps.filter { it.startsWith("SCAN metadata") || "idx_metadata_type" in it }.shouldBeEmpty()
        }

        test("nothing is left of a deleted show or user") {
            val user = library.addUser("user")
            val shows = listOf("a", "b").map { library.addShow(it, mapOf(1 to 1)) }
            shows.forEach { newEpisodes.setFollowing(user, it, true, ContentAccess.All) }
            newEpisodes.markSeen(user, now)
            db.deleteFrom(METADATA).where(METADATA.ID.eq(shows.first())).awaitFirstOrNull()
            db.fetchCount(SHOW_FOLLOW) shouldBe 1
            db.deleteFrom(USER).awaitFirstOrNull()
            db.fetchCount(SHOW_FOLLOW) + db.fetchCount(NEW_EPISODES_STATE) shouldBe 0
        }
    })
