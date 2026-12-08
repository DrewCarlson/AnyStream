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

import anystream.data.NextDownloadQueries
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.api.NextDownloads
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class NextDownloadQueriesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val watched by bindForTest({ WatchedMediaDao(db) })
        val queries by bindForTest({ NextDownloadQueries(MetadataDao(db), MediaLinkDao(db), WatchedMediaDao(db)) })

        fun NextDownloads?.episodes() = this?.files?.map { file -> file.episodes.map { it.id.value.removePrefix("show-") } }

        test("the next episodes with a file follow the one that was watched last") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(0 to 1, 1 to 3, 2 to 3), hasFile = { season, episode -> season != 1 || episode != 3 })

            suspend fun find(count: Int) = queries.find(show, user, ContentAccess.All, count).episodes()

            find(3) shouldBe listOf("s1e1", "s1e2", "s2e1").map { listOf(it) }
            watched.markWatched(user, MetadataId("show-s2e2"), Clock.System.now() - 1.days)
            watched.markWatched(user, MetadataId("show-s1e1"))
            // Those that were watched before are left out.
            find(5) shouldBe listOf("s1e2", "s2e1", "s2e3").map { listOf(it) }
            watched.markWatched(user, MetadataId("show-s2e3"))
            find(5) shouldBe emptyList()
        }

        test("a file with several episodes counts once") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, episode -> episode == 3 })
            val file = library.addFile(listOf("show-s1e1", "show-s1e2").map { MetadataId(it) }, show)
            queries.find(show, user, ContentAccess.All, 2).episodes() shouldBe listOf(listOf("s1e1", "s1e2"), listOf("s1e3"))

            watched.markWatched(user, MetadataId("show-s1e1"))
            queries.find(show, user, ContentAccess.All, 2)?.watched shouldBe emptySet()
            watched.markWatched(user, MetadataId("show-s1e2"))
            queries.find(show, user, ContentAccess.All, 2)?.watched shouldBe setOf(file)
        }

        test("titles that aren't shows or that the user can't see have none") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            val show = library.addShow("adults", mapOf(1 to 1), minAge = 18)
            queries.find(movie, user, ContentAccess.All, 3) shouldBe null
            queries.find(show, user, ContentAccess(maxAge = 12), 3) shouldBe null
        }
    })
