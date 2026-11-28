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

import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class PlaybackHistoryDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val history by bindForTest({ PlaybackHistoryDao(db) })
        val now = Clock.System.now()

        suspend fun fileOf(title: MetadataId) = MediaLinkDao(db).findByMetadataId(title, ContentAccess.All).first().id

        suspend fun play(
            user: UserId,
            title: MetadataId,
            watched: Duration = 10.minutes,
            startedAt: Instant = now,
            file: MediaLinkId? = null,
        ): Int? {
            val state = PlaybackState(PlaybackStateId("state"), file ?: fileOf(title), title, user, 1.minutes, 100.minutes, now, now)
            return history.insert(state, startedAt, watched)
        }

        suspend fun find(
            user: UserId,
            access: ContentAccess = ContentAccess.All,
        ) = history.find(user, access, limit = 50).entries

        test("pages end at the last entry and stay complete when something is added") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            val ids = (1..5).map { play(user, movie).shouldNotBeNull() }
            val first = history.find(user, ContentAccess.All, limit = 2)
            play(user, movie)
            val second = history.find(user, ContentAccess.All, limit = 2, before = first.nextCursor?.let(HistoryCursor::parse))
            val third = history.find(user, ContentAccess.All, limit = 2, before = second.nextCursor?.let(HistoryCursor::parse))
            listOf(first, second, third).flatMap { it.entries }.map { it.id } shouldBe ids.reversed()
            third.nextCursor.shouldBeNull()
            history
                .find(user, ContentAccess.All, limit = 2, before = HistoryCursor(now, ids[2]))
                .nextCursor
                .shouldBeNull()
        }

        test("what was played earlier but arrived later is in its place") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            val today = play(user, movie)
            val sameTime = play(user, movie)
            val yesterday = play(user, movie, startedAt = now - 1.days)
            val before = play(user, movie, startedAt = now - 2.days)
            find(user).map { it.id } shouldBe listOf(sameTime, today, yesterday, before)
            var cursor: HistoryCursor? = null
            val ids = List(4) {
                val page = history.find(user, ContentAccess.All, limit = 1, before = cursor)
                cursor = page.nextCursor?.let(HistoryCursor::parse)
                page.entries.single().id
            }
            ids shouldBe listOf(sameTime, today, yesterday, before)
            cursor.shouldBeNull()
            listOf("", "1", "@", "x@$now", "1@x").forEach { HistoryCursor.parse(it).shouldBeNull() }
        }

        test("entries name the show and all episodes of the file, also when these are gone") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, _ -> false })
            val file = library.addFile(listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2")), show)
            play(user, MetadataId("show-s1e1"), file = file)
            val movie = library.addMovie("movie")
            play(user, movie)

            db.execute("UPDATE media_link SET missing_since = 1")
            val (movieEntry, episode) = find(user)
            movieEntry.run { listOf(title, showTitle, metadataId, showId, season) } shouldBe listOf("movie", null, movie, null, null)
            episode.run { listOf(title, showTitle, season, episode.episode, lastEpisode) } shouldBe listOf("show-s1e1", "show", 1, 1, 2)
            episode.showId shouldBe show
            episode.metadataId shouldBe MetadataId("show-s1e1")

            db.execute("DELETE FROM media_link")
            db.execute("DELETE FROM metadata")
            find(user).map { it.title } shouldBe listOf("movie", "show-s1e1")
            find(user).flatMap { listOfNotNull(it.metadataId, it.showId) }.shouldBeEmpty()
            history.fetchStats(now - 1.days).titles.map { it.title to it.isShow } shouldBe listOf("movie" to false, "show" to true)
        }

        test("the history of a file follows it to the right title") {
            val user = library.addUser("user")
            val wrong = library.addMovie("wrong")
            val file = fileOf(wrong)
            play(user, wrong)
            val show = library.addShow("show", mapOf(2 to 2), hasFile = { _, _ -> false })
            val episodes = listOf(MetadataId("show-s2e1"), MetadataId("show-s2e2"))
            MediaLinkDao(db).updateMetadataIds(MediaLinkMetadataUpdate(file, episodes[0], show, episodes.drop(1)))
            find(user).single().run {
                listOf(title, showTitle, season, episode, lastEpisode, metadataId) shouldBe
                    listOf("show-s2e1", "show", 2, 1, 2, episodes[0])
            }

            // Matched to something else while it was played.
            play(user, wrong, file = file)
            find(user).map { it.metadataId }.distinct() shouldBe listOf(episodes[0])

            MediaLinkDao(db).updateMetadataIds(MediaLinkMetadataUpdate(file))
            find(user).size shouldBe 2
        }

        test("the history of a file goes to the one that takes its place, and follows that one") {
            val user = library.addUser("user")
            val links = MediaLinkDao(db)
            val old = library.addMovie("old")
            val copy = library.addMovie("copy")
            val other = library.addMovie("other")

            // Its new name belongs to the title of the copy.
            play(user, old)
            links.mergeInto(fileOf(old), fileOf(copy), RenamedTitle.FORGET) shouldBe true
            find(user).single().run { title to metadataId } shouldBe ("copy" to copy)

            // A copy without a title gets one later.
            val unknown = library.addFile(copy)
            links.updateMetadataIds(MediaLinkMetadataUpdate(unknown))
            val known = links.all().single { it.metadataId == copy }.id
            links.mergeInto(known, unknown, RenamedTitle.FORGET) shouldBe true
            find(user).single().metadataId shouldBe copy
            links.updateMetadataIds(MediaLinkMetadataUpdate(unknown, other, other))
            find(user).single().title shouldBe "other"

            // A better version of the same title.
            val better = library.addFile(other)
            links.movePositions(unknown, better) shouldBe true
            links.deleteById(unknown) shouldBe true
            find(user).single().title shouldBe "other"
            links.updateMetadataIds(MediaLinkMetadataUpdate(better, copy, copy))
            find(user).single().run { title to metadataId } shouldBe ("copy" to copy)
        }

        test("limits hide titles before they are counted, and those that nobody knows the rating of") {
            val user = library.addUser("user")
            val visible = library.addMovie("visible", minAge = 6)
            val hidden = library.addMovie("hidden", minAge = 18)
            val gone = library.addMovie("gone", minAge = 0)
            val otherLibrary = library.addMovie("other", hasFile = false, minAge = 0)
            val file = library.addFile(otherLibrary, directory = library.addDirectory(MediaKind.MOVIE))
            play(user, visible)
            repeat(3) { play(user, hidden) }
            play(user, gone)
            play(user, otherLibrary, file = file)
            db.execute("DELETE FROM media_link WHERE metadata_id = 'gone'")
            db.execute("DELETE FROM metadata WHERE id = 'gone'")

            val byAge = ContentAccess(maxAge = 12)
            history.find(user, byAge, limit = 2).run {
                entries.map { it.title } shouldBe listOf("other", "visible")
                nextCursor.shouldBeNull()
            }
            val byLibrary = ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)))
            find(user, byLibrary).map { it.title }.distinct() shouldBe listOf("hidden", "visible")
            find(user, ContentAccess(emptySet())).shouldBeEmpty()
            find(user).size shouldBe 6
        }

        test("users only delete their own entries, whose ids are not used again") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            val movie = library.addMovie("movie")
            val id = play(user, movie).shouldNotBeNull()
            history.delete(other, id) shouldBe false
            history.deleteAll(other)
            history.update(id, 20.minutes, isComplete = true) shouldBe true
            find(user).single().run { watched to isComplete } shouldBe (20.minutes to true)
            history.delete(user, id) shouldBe true
            history.delete(user, id) shouldBe false
            history.exists(id) shouldBe false

            val next = play(other, movie).shouldNotBeNull()
            next shouldBe id + 1
            history.update(id, 20.minutes, isComplete = true) shouldBe false
            db.execute("DELETE FROM user WHERE id = 'other'")
            db.fetchCount(PLAYBACK_HISTORY) shouldBe 0
        }

        test("statistics add up what was played in the time") {
            val (ann, bob) = listOf("ann", "bob").map { library.addUser(it) }
            library.addUser("nobody")
            val movie = library.addMovie("movie")
            library.addShow("show", mapOf(1 to 2))
            history.fetchStats(now - 7.days).run { listOf(plays, watched, users, titles) } shouldBe
                listOf(0, Duration.ZERO, emptyList<Any>(), emptyList<Any>())

            play(ann, movie, 2.hours, now - 1.days)
            play(ann, movie, 9.hours, now - 8.days)
            play(bob, movie, 1.hours, now - 2.days)
            play(bob, MetadataId("show-s1e1"), 2.hours)
            play(bob, MetadataId("show-s1e2"), 2.hours, now - 6.days)

            val stats = history.fetchStats(now - 7.days)
            stats.plays shouldBe 4
            stats.watched shouldBe 7.hours
            stats.users.map { Triple(it.user.username, it.plays, it.watched) } shouldBe
                listOf(Triple("bob", 3, 5.hours), Triple("ann", 1, 2.hours))
            stats.users.map { it.lastPlayedAt } shouldBe listOf(now, now - 1.days)
            stats.titles.map { listOf(it.title, it.isShow, it.plays, it.users, it.watched) } shouldBe
                listOf(listOf("show", true, 2, 1, 4.hours), listOf("movie", false, 2, 2, 3.hours))
        }
    })
