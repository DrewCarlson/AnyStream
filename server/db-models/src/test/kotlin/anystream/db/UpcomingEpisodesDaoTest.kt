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

import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

class UpcomingEpisodesDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val newEpisodes by bindForTest({ NewEpisodesDao(db) })
        val upcoming by bindForTest({ UpcomingEpisodesDao(db) })
        val now = Instant.parse("2026-01-10T18:00:00Z")

        fun setAirDate(
            episode: String,
            date: String,
        ) = db.execute("UPDATE metadata SET first_available_at = ? WHERE id = ?", "${date}T00:00:00Z", episode)

        suspend fun follow(
            user: UserId,
            show: MetadataId,
        ) = newEpisodes.setFollowing(user, show, true, ContentAccess.All)

        suspend fun find(
            user: UserId,
            access: ContentAccess = ContentAccess.All,
            days: Int = 60,
        ) = upcoming.find(user, access, days, now).map { it.metadataId.value }

        test("only followed shows are listed, the next episode first") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            val show = library.addShow("show", mapOf(1 to 1, 2 to 3), hasFile = { season, _ -> season == 1 })
            library.addShow("unknown", mapOf(1 to 1), hasFile = { _, _ -> false })
            follow(user, show)
            setAirDate("show-s2e1", "2026-01-11")
            setAirDate("show-s2e2", "2026-01-18")
            setAirDate("show-s2e3", "2026-01-25")
            setAirDate("unknown-s1e1", "2026-01-11")

            val episodes = upcoming.find(user, ContentAccess.All, days = 60, now)
            episodes.map { it.metadataId.value } shouldBe listOf("show-s2e1", "show-s2e2", "show-s2e3")
            episodes.first().run {
                listOf(title, showId, showTitle, season, episode) shouldBe listOf("show-s2e1", show, "show", 2, 1)
                airDate shouldBe LocalDate(2026, 1, 11)
            }
            episodes.map { it.isSeasonStart to it.isSeasonEnd } shouldBe listOf(true to false, false to false, false to true)
            find(other).shouldBeEmpty()
        }

        test("watched shows are followed unless the user doesn't want that") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 2), hasFile = { _, episode -> episode == 1 })
            setAirDate("show-s1e2", "2026-01-11")
            WatchedMediaDao(db).markWatched(user, MetadataId("show-s1e1"))
            find(user) shouldBe listOf("show-s1e2")
            newEpisodes.setFollowsWatched(user, false)
            find(user).shouldBeEmpty()
        }

        test("the period goes from yesterday to the last day") {
            val user = library.addUser("user")
            follow(user, library.addShow("show", mapOf(1 to 5), hasFile = { _, _ -> false }))
            listOf("2026-01-08", "2026-01-09", "2026-01-10", "2026-01-17", "2026-01-18").forEachIndexed { index, date ->
                setAirDate("show-s1e${index + 1}", date)
            }
            find(user, days = 7) shouldBe listOf("show-s1e2", "show-s1e3", "show-s1e4")
        }

        test("episodes with a file and specials are left out") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(0 to 1, 1 to 5), hasFile = { season, episode -> season == 1 && episode <= 2 })
            follow(user, show)
            listOf("show-s0e1", "show-s1e1", "show-s1e2", "show-s1e3", "show-s1e4", "show-s1e5").forEach { setAirDate(it, "2026-01-11") }
            db.execute("UPDATE media_link SET missing_since = 1 WHERE metadata_id = 'show-s1e2'")
            library.addFile(listOf(MetadataId("show-s1e3"), MetadataId("show-s1e4")), show)
            find(user) shouldBe listOf("show-s1e2", "show-s1e5")
        }

        test("hidden shows are left out") {
            val user = library.addUser("user")
            val show = library.addShow("adults", mapOf(1 to 2), hasFile = { _, episode -> episode == 1 }, minAge = 18)
            follow(user, show)
            setAirDate("adults-s1e2", "2026-01-11")
            find(user) shouldBe listOf("adults-s1e2")
            val limits = listOf(ContentAccess(maxAge = 12), ContentAccess(libraryIds = emptySet()))
            limits.forEach { access ->
                find(user, access).shouldBeEmpty()
                upcoming.findNextAirDate(show, access, now) shouldBe null
            }
        }

        test("the next date of a show is known without following it") {
            val show = library.addShow("show", mapOf(1 to 4), hasFile = { _, episode -> episode == 2 })
            upcoming.findNextAirDate(show, ContentAccess.All, now) shouldBe null
            setAirDate("show-s1e1", "2026-01-09")
            setAirDate("show-s1e2", "2026-01-10")
            setAirDate("show-s1e3", "2026-01-20")
            setAirDate("show-s1e4", "2026-01-15")
            upcoming.findNextAirDate(show, ContentAccess.All, now) shouldBe LocalDate(2026, 1, 15)
        }
    })
