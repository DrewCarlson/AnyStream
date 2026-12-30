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

import anystream.data.UserMediaStateQueries
import anystream.data.WatchingQueries
import anystream.data.isWatched
import anystream.db.tables.references.METADATA
import anystream.db.util.awaitInto
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserMediaState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.jooq.DSLContext
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.Query
import org.jooq.impl.DSL
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class WatchedStateTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val watchedMediaDao by bindForTest({ WatchedMediaDao(db) })
        val playbackStatesDao by bindForTest({ PlaybackStatesDao(db) })
        val states by bindForTest({ UserMediaStateQueries(db, MetadataDao(db), playbackStatesDao, watchedMediaDao) })
        val watching by bindForTest({ WatchingQueries(db, MetadataDao(db), MediaLinkDao(db), playbackStatesDao) })

        fun id(value: String) = MetadataId(value)

        suspend fun setWatched(
            user: UserId,
            title: String,
            isWatched: Boolean = true,
        ) {
            val titles = states
                .findTitles(
                    id(title),
                    access = ContentAccess.All,
                    includeSpecials = false,
                    includeUnreleased = !isWatched,
                ).shouldNotBeNull()
            watchedMediaDao.setWatched(user, titles.ids, isWatched)
        }

        suspend fun home(
            user: UserId,
            limit: Int = 20,
        ) = watching.findWatching(user, access = ContentAccess.All, watchingLimit = 10, nextUpLimit = limit)

        suspend fun nextUp(
            user: UserId,
            limit: Int = 20,
        ) = home(user, limit).nextUp.map {
            it.show.id shouldBe it.upNext.episode.showId
            it.upNext.playbackState.shouldBeNull()
            it.watchedAt.shouldNotBeNull()
            it.upNext.episode.id.value
        }

        test("marking sets the time, forgets the position and only concerns one user") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            val movie = library.addMovie("movie")
            listOf(user, other).forEach { library.addPosition(it, movie) }

            val before = Clock.System.now()
            watchedMediaDao.markWatched(user, movie, before - 1.days)
            watchedMediaDao.setWatched(user, listOf(movie), isWatched = true)
            val state = states.findStates(user, access = ContentAccess.All, titles = listOf(movie)).getValue(movie)
            (state.watchedAt.shouldNotBeNull() >= before) shouldBe true
            state.progress.shouldBeNull()
            state.isWatched shouldBe true
            states.findStates(other, access = ContentAccess.All, titles = listOf(movie)) shouldBe
                mapOf(movie to UserMediaState(progress = 0.5f))

            library.addPosition(user, movie)
            watchedMediaDao.setWatched(user, listOf(movie), isWatched = false)
            states.findStates(user, access = ContentAccess.All, titles = listOf(movie)) shouldBe mapOf(movie to UserMediaState())
            playbackStatesDao.findByUserIdAndMetadataId(user, movie, ContentAccess.All).shouldBeNull()
            playbackStatesDao.findByUserIdAndMetadataId(other, movie, ContentAccess.All).shouldNotBeNull()
        }

        test("episodes are searched by their show or season, not by their type") {
            val queries = mutableListOf<Query>()
            val listener = object : ExecuteListener {
                override fun executeStart(ctx: ExecuteContext) {
                    ctx.query()?.let(queries::add)
                }
            }
            val recorded = DSL.using(db.configuration().derive(listener))
            val metadataDao = MetadataDao(recorded)
            val recordedStates =
                UserMediaStateQueries(recorded, metadataDao, PlaybackStatesDao(recorded), WatchedMediaDao(recorded))
            val (show, season) = id("show") to id("season")
            metadataDao.findAllByParentIdAndType(season, MediaType.TV_EPISODE)
            metadataDao.findAllByRootIdAndType(show, MediaType.TV_EPISODE)
            recordedStates.findStates(UserId("user"), access = ContentAccess.All, shows = listOf(show, id("other")))
            recordedStates.findStates(UserId("user"), access = ContentAccess.All, seasons = listOf(season))
            recordedStates.findStates(UserId("user"), access = ContentAccess.All, shows = listOf(show), seasons = listOf(season))
            queries.size shouldBe 10

            fun findPlan(query: Query) = db.fetch("EXPLAIN QUERY PLAN " + db.renderInlined(query)).getValues("detail", String::class.java)
            queries.flatMap(::findPlan).filter { " metadata " in it }.forEach { it shouldContain Regex("idx_metadata_(root|parent) ") }
            listOf(true, false).forEach { isWatched ->
                val shows = db
                    .select(METADATA.ID)
                    .from(METADATA)
                    .where(
                        METADATA.MEDIA_TYPE.eq(MediaType.TV_SHOW),
                        isWatched(UserId("user"), MediaType.TV_SHOW, isWatched, ContentAccess.All),
                    )
                val steps = findPlan(shows).filter { " episode " in it }
                steps.size shouldBe 2
                steps.forEach { it shouldContain "idx_metadata_root " }
            }
        }

        test("more episodes than a statement has parameters are marked at once") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 1100), hasFile = { _, episode -> episode > 1090 }, airedAt = Clock.System.now() - 1.days)
            setWatched(user, "show")
            val ids = (1..1100).map { id("show-s1e$it") }
            states.findStates(user, access = ContentAccess.All, titles = ids).values.count(UserMediaState::isWatched) shouldBe 1100
            setWatched(user, "show", isWatched = false)
            watchedMediaDao.findWatchedAt(user, ids).shouldBeEmpty()
        }

        test("the latest position of a title counts unless it is complete") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            val now = Clock.System.now()
            library.addPosition(user, movie, 20.minutes, now)
            library.addPosition(user, movie, 95.minutes, now + 1.minutes)
            states
                .findStates(user, access = ContentAccess.All, titles = listOf(movie))
                .getValue(movie)
                .progress
                .shouldBeNull()
            home(user).currentlyWatching.playbackStates.shouldBeEmpty()

            library.addPosition(user, movie, 30.minutes, now + 2.minutes)
            states.findStates(user, access = ContentAccess.All, titles = listOf(movie)).getValue(movie).progress shouldBe 0.3f
            home(user).currentlyWatching.run { movies.keys shouldBe setOf(playbackStates.single().id) }
        }

        test("shows and seasons count their regular episodes with a file that weren't watched") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(0 to 2, 1 to 3, 2 to 2), hasFile = { season, episode -> season != 2 && episode != 3 })
            library.addFile(id("show-s2e1"), show, Descriptor.SUBTITLE)
            library.addFile(id("show-s1e1"), show)
            val seasons = (0..2).map { id("show-s$it") }
            library.addShow("missing", mapOf(1 to 1), hasFile = { _, _ -> false })

            suspend fun counts() =
                states
                    .findStates(
                        user,
                        access = ContentAccess.All,
                        shows = listOf(show, id("missing")),
                        seasons = seasons,
                    ).map { it.value.unwatchedCount }

            counts() shouldBe listOf(2, null, 2, 2, null)
            watchedMediaDao.markWatched(user, id("show-s1e1"))
            counts() shouldBe listOf(1, null, 2, 1, null)

            setWatched(user, "show")
            counts() shouldBe listOf(0, null, 2, 0, null)
            setWatched(user, "show-s0")
            counts() shouldBe listOf(0, null, 0, 0, null)
            setWatched(user, "show", isWatched = false)
            counts() shouldBe listOf(2, null, 0, 2, null)
            states.findStates(null, access = ContentAccess.All, shows = listOf(show)).shouldBeEmpty()
        }

        test("shows and seasons are partly watched once an episode was started, until all or none are") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(0 to 1, 1 to 2, 2 to 1))
            val seasons = (0..2).map { id("show-s$it") }

            suspend fun partlyWatched() =
                states
                    .findStates(user, access = ContentAccess.All, shows = listOf(show), seasons = seasons)
                    .filterValues(UserMediaState::isPartlyWatched)
                    .keys

            partlyWatched().shouldBeEmpty()
            library.addPosition(user, id("show-s0e1"))
            partlyWatched() shouldBe setOf(seasons[0])
            watchedMediaDao.setWatched(user, listOf(id("show-s0e1")), isWatched = false)

            library.addPosition(user, id("show-s1e1"))
            partlyWatched() shouldBe setOf(show, seasons[1])
            library.addPosition(user, id("show-s1e1"), 95.minutes, Clock.System.now() + 1.minutes)
            partlyWatched().shouldBeEmpty()
            setWatched(user, "show-s1")
            partlyWatched() shouldBe setOf(show)
            setWatched(user, "show")
            partlyWatched().shouldBeEmpty()

            // One is watched again.
            library.addPosition(user, id("show-s2e1"))
            states.findStates(user, access = ContentAccess.All, shows = listOf(show)).getValue(show).run {
                isWatched shouldBe true
                canMarkWatched shouldBe true
                canMarkUnwatched shouldBe true
            }
            setWatched(user, "show")
            partlyWatched().shouldBeEmpty()
        }

        test("episodes that are still to come are not marked with their show") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 2), hasFile = { _, episode -> episode == 1 }, airedAt = Clock.System.now() + 7.days)
            setWatched(user, "show")
            watchedMediaDao.findWatchedAt(user, listOf(id("show-s1e1"), id("show-s1e2"))).keys shouldBe setOf(id("show-s1e1"))
            nextUp(user).shouldBeEmpty()

            library.addFile(id("show-s1e2"), id("show"))
            nextUp(user) shouldBe listOf("show-s1e2")
            states.findTitles(id("unknown"), access = ContentAccess.All, includeSpecials = true).shouldBeNull()
        }

        test("lists can be restricted to what is watched") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            listOf("seen", "new").forEach { library.addMovie(it) }
            listOf("all", "some", "none").forEach { library.addShow(it, mapOf(0 to 1, 1 to 2)) }
            library.addShow("missing", mapOf(1 to 1), hasFile = { _, _ -> false })
            listOf("seen", "all", "some-s1e1").forEach { setWatched(user, it) }

            suspend fun find(
                user: UserId,
                type: MediaType,
                isWatched: Boolean,
            ) = db
                .select(METADATA.ID)
                .from(METADATA)
                .where(METADATA.MEDIA_TYPE.eq(type), isWatched(user, type, isWatched, ContentAccess.All))
                .awaitInto<MetadataId>()
                .map(MetadataId::value)

            find(user, MediaType.MOVIE, true) shouldBe listOf("seen")
            find(user, MediaType.MOVIE, false) shouldBe listOf("new")
            find(user, MediaType.TV_SHOW, true) shouldBe listOf("all")
            find(user, MediaType.TV_SHOW, false) shouldContainExactlyInAnyOrder listOf("some", "none", "missing")
            find(other, MediaType.TV_SHOW, true).shouldBeEmpty()
        }

        test("next up is the next unwatched episode with a file, the latest activity first") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            val now = Clock.System.now()
            library.addShow("a", mapOf(0 to 1, 1 to 2, 2 to 3), hasFile = { season, episode -> season != 2 || episode != 1 })
            library.addShow("b", mapOf(1 to 2))
            library.addShow("c", mapOf(0 to 1, 1 to 1))
            library.addShow("special", mapOf(0 to 2, 1 to 1))
            nextUp(user).shouldBeEmpty()

            watchedMediaDao.markWatched(user, id("a-s1e2"), now)
            watchedMediaDao.markWatched(user, id("b-s1e1"), now + 1.minutes)
            // Nothing is left of this one, and specials don't start a show.
            watchedMediaDao.markWatched(user, id("c-s1e1"), now)
            watchedMediaDao.markWatched(user, id("special-s0e1"), now)
            nextUp(user) shouldBe listOf("b-s1e2", "a-s2e2")
            nextUp(user, limit = 1) shouldBe listOf("b-s1e2")
            nextUp(user, limit = 0).shouldBeEmpty()
            nextUp(other).shouldBeEmpty()

            // An earlier episode is watched again, what was watched since is skipped.
            watchedMediaDao.markWatched(user, id("a-s2e2"), now + 2.minutes)
            watchedMediaDao.markWatched(user, id("a-s1e1"), now + 3.minutes)
            nextUp(user) shouldBe listOf("a-s2e3", "b-s1e2")
        }

        test("a season that is marked as watched continues with the next one") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 3, 2 to 1))
            setWatched(user, "show-s1")
            nextUp(user) shouldBe listOf("show-s2e1")
            setWatched(user, "show")
            nextUp(user).shouldBeEmpty()
        }

        test("a show in progress is not next up") {
            val user = library.addUser("user")
            val now = Clock.System.now()
            library.addShow("show", mapOf(1 to 4))
            watchedMediaDao.markWatched(user, id("show-s1e1"), now)
            library.addPosition(user, id("show-s1e2"), 10.minutes, now - 1.hours)
            library.addPosition(user, id("show-s1e3"), 20.minutes, now - 2.hours)
            home(user).run {
                nextUp.shouldBeEmpty()
                val state = currentlyWatching.playbackStates.single()
                currentlyWatching.tvShows
                    .getValue(state.id)
                    .first.id shouldBe id("show-s1e2")
                currentlyWatching.tvSeasons.map { it.id } shouldBe listOf(id("show-s1"))
            }

            watchedMediaDao.setWatched(user, listOf(id("show-s1e2"), id("show-s1e3")), isWatched = true)
            nextUp(user) shouldBe listOf("show-s1e4")
            // Its player is still open in the credits.
            watchedMediaDao.setWatched(user, listOf(id("show-s1e3")), isWatched = false)
            library.addPosition(user, id("show-s1e3"), 95.minutes, now + 1.hours)
            nextUp(user) shouldBe listOf("show-s1e4")
        }

        test("a later episode that was watched since replaces an unfinished one") {
            val user = library.addUser("user")
            val now = Clock.System.now()
            library.addShow("show", mapOf(1 to 5))
            library.addShow("other", mapOf(1 to 2))
            library.addPosition(user, id("show-s1e2"), 10.minutes, now - 3.hours)
            watchedMediaDao.markWatched(user, id("other-s1e1"), now - 2.hours)
            watchedMediaDao.markWatched(user, id("show-s1e3"), now - 1.hours)
            home(user).currentlyWatching.playbackStates.shouldBeEmpty()
            nextUp(user) shouldBe listOf("show-s1e4", "other-s1e2")

            // Going back to it afterwards counts again.
            library.addPosition(user, id("show-s1e2"), 20.minutes, now)
            home(user).run {
                currentlyWatching.tvShows.values.map { it.first.id } shouldBe listOf(id("show-s1e2"))
                nextUp.map { it.show.id } shouldBe listOf(id("other"))
            }
        }

        test("only the episodes of shows in progress are read to find a later one") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 5))
            val queries = mutableListOf<Query>()
            val listener = object : ExecuteListener {
                override fun executeStart(ctx: ExecuteContext) {
                    ctx.query()?.let(queries::add)
                }
            }
            val recorded = DSL.using(db.configuration().derive(listener))
            val recordedWatching =
                WatchingQueries(recorded, MetadataDao(recorded), MediaLinkDao(recorded), PlaybackStatesDao(recorded))

            suspend fun findPlans(): List<List<String>> {
                queries.clear()
                recordedWatching.findWatching(user, ContentAccess.All, watchingLimit = 10, nextUpLimit = 10)
                return queries
                    .map { db.fetch("EXPLAIN QUERY PLAN " + db.renderInlined(it)).getValues("detail", String::class.java) }
                    .filter { steps -> steps.any { " later " in it } }
            }
            findPlans().shouldBeEmpty()

            library.addPosition(user, id("show-s1e2"), 10.minutes, Clock.System.now())
            val steps = findPlans().single()
            val later = steps.indexOfFirst { " later " in it }
            steps[later] shouldContain "idx_metadata_root "
            (steps.indexOfFirst { " playback_state " in it } in 0..<later) shouldBe true
        }

        test("more finished titles than are shown don't hide what is in progress") {
            val user = library.addUser("user")
            val now = Clock.System.now()
            (1..12).forEach { library.addPosition(user, library.addMovie("movie$it"), 95.minutes, now) }
            library.addPosition(user, library.addMovie("open"), 10.minutes, now - 1.hours)
            home(user)
                .currentlyWatching.movies.values
                .map { it.id } shouldBe listOf(id("open"))
        }

        test("a removed show comes back when something of it is watched again") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(0 to 1, 1 to 4))
            library.addShow("other", mapOf(1 to 2))
            listOf("show-s1e1", "other-s1e1").forEach { watchedMediaDao.markWatched(user, id(it), Clock.System.now() - 1.minutes) }
            listOf("show-s0e1", "show-s1e2").forEach { library.addPosition(user, id(it)) }

            repeat(2) {
                val titles = states.findTitles(show, access = ContentAccess.All, includeSpecials = true).shouldNotBeNull()
                watchedMediaDao.removePositions(user, titles.ids, show)
                home(user).currentlyWatching.playbackStates.shouldBeEmpty()
                nextUp(user) shouldBe listOf("other-s1e2")
            }
            states.findStates(user, access = ContentAccess.All, shows = listOf(show)).getValue(show).unwatchedCount shouldBe 3

            watchedMediaDao.markWatched(user, id("show-s1e2"), Clock.System.now() + 1.minutes)
            nextUp(user) shouldBe listOf("show-s1e3", "other-s1e2")
        }

        test("a file with several episodes counts for all of them") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 4), hasFile = { _, episode -> episode > 2 })
            val double = library.addFile(listOf(id("show-s1e1"), id("show-s1e2")), show)
            val mediaLinkDao = MediaLinkDao(db)

            states.findStates(user, access = ContentAccess.All, shows = listOf(show)).getValue(show).unwatchedCount shouldBe 4
            mediaLinkDao.findByMetadataId(id("show-s1e2"), ContentAccess.All).single().run { id to metadataId } shouldBe
                (double to id("show-s1e2"))

            library.addPosition(user, id("show-s1e1"))
            val episodes = listOf(id("show-s1e1"), id("show-s1e2"))
            states.findStates(user, access = ContentAccess.All, titles = episodes).values.map { it.progress } shouldBe listOf(0.5f, 0.5f)

            // Finished while the player is still open.
            watchedMediaDao.removePositions(user, listOf(id("show-s1e2")))
            playbackStatesDao.all().shouldBeEmpty()
            library.addPosition(user, id("show-s1e1"), 99.minutes)
            nextUp(user) shouldBe listOf("show-s1e3")

            setWatched(user, "show-s1e1")
            nextUp(user) shouldBe listOf("show-s1e2")
            setWatched(user, "show-s1e2")
            nextUp(user) shouldBe listOf("show-s1e3")

            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(double, id("show-s1e1"), show))
            mediaLinkDao.findByMetadataId(id("show-s1e2"), ContentAccess.All).shouldBeEmpty()
            states.findStates(user, access = ContentAccess.All, shows = listOf(show)).getValue(show).unwatchedCount shouldBe 2
        }
    })
