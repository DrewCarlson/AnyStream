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

import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull

class WatchlistTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val watchlist by bindForTest({ WatchlistDao(db) })

        suspend fun titles(
            user: UserId,
            access: ContentAccess = ContentAccess.All,
        ) = watchlist.findTitles(user, access).map { it.id.value }

        test("the last added title is first, and adding it again changes nothing") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            val movies = listOf("a", "b").map { library.addMovie(it) }
            val show = library.addShow("show", mapOf(1 to 2))
            (movies + show + movies.first()).forEach { watchlist.add(user, it, ContentAccess.All) shouldBe true }
            watchlist.add(other, show, ContentAccess.All) shouldBe true

            titles(user) shouldBe listOf("show", "b", "a")
            watchlist.contains(user, movies.first()) shouldBe true
            watchlist.contains(other, movies.first()) shouldBe false

            repeat(2) { watchlist.remove(user, show, ContentAccess.All) shouldBe true }
            titles(user) shouldBe listOf("b", "a")
            titles(other) shouldBe listOf("show")
        }

        test("only movies and shows that the user can see can be added") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 1))
            library.addMovie("adults", minAge = 18)
            listOf("unknown", "show-s1", "show-s1e1").forEach {
                watchlist.add(user, MetadataId(it), ContentAccess.All) shouldBe false
            }
            watchlist.add(user, MetadataId("adults"), ContentAccess(maxAge = 12)) shouldBe false
            titles(user).shouldBeEmpty()
        }

        test("a title stays while its files are missing or it is hidden") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie", minAge = 18)
            watchlist.add(user, movie, ContentAccess.All)
            db.execute("UPDATE media_link SET missing_since = 1")
            titles(user) shouldBe listOf("movie")
            titles(user, ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)))) shouldBe listOf("movie")

            titles(user, ContentAccess(maxAge = 12)).shouldBeEmpty()
            db.deleteFrom(MEDIA_LINK).awaitFirstOrNull()
            titles(user) shouldBe listOf("movie")
        }

        test("nothing is left of a deleted title or user") {
            val user = library.addUser("user")
            listOf("a", "b").map { library.addMovie(it) }.forEach { watchlist.add(user, it, ContentAccess.All) }
            db.deleteFrom(METADATA).where(METADATA.ID.eq(MetadataId("a"))).awaitFirstOrNull()
            titles(user) shouldBe listOf("b")
            db.deleteFrom(USER).awaitFirstOrNull()
            db.fetchCount(USER_LIST) + db.fetchCount(USER_LIST_ITEM) shouldBe 0
        }
    })
