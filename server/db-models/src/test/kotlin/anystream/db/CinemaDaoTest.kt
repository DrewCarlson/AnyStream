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

import anystream.models.ContentAccess
import anystream.models.ExtraType
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe

class CinemaDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ CinemaDao(db) })

        test("everyone turns it on for themselves") {
            val user = library.addUser("user")
            dao.isOn(user) shouldBe false
            repeat(2) { dao.setOn(user, true) }
            dao.isOn(user) shouldBe true
            dao.isOn(library.addUser("other")) shouldBe false
            dao.setOn(user, false)
            dao.isOn(user) shouldBe false
        }

        test("only trailers of movies that can be watched and are new to the user") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            listOf("new", "seen", "started").forEach { library.addExtra(library.addMovie(it)) }
            val trailer = library.addExtra(movie)
            library.addExtra(library.addMovie("other extra"), ExtraType.INTERVIEW)
            library.addExtra(library.addMovie("only a trailer", hasFile = false))
            library.addExtra(library.addShow("show", mapOf(1 to 1)))
            WatchedMediaDao(db).setWatched(user, listOf(library.addMovie("unrelated"), MetadataId("seen")), true)
            library.addPosition(user, MetadataId("started"))

            suspend fun find(before: String) = dao.findTrailers(user, MetadataId(before), minAge = null, ContentAccess.All, limit = 3)
            find("movie").map { it.movieTitle } shouldBe listOf("new")
            find("new").single().mediaLinkId shouldBe trailer
        }

        test("every movie has one trailer, up to the limit") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            repeat(4) { number -> library.addMovie("$number").let { id -> repeat(2) { library.addExtra(id) } } }
            dao.findTrailers(user, movie, minAge = null, ContentAccess.All, limit = 10).map { it.movieTitle } shouldContainExactlyInAnyOrder
                listOf("0", "1", "2", "3")
            dao.findTrailers(user, movie, minAge = null, ContentAccess.All, limit = 3) shouldHaveSize 3
        }

        test("trailers fit the user and the movie") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie", minAge = 6)
            library.addExtra(library.addMovie("family", minAge = 6))
            library.addExtra(library.addMovie("horror", minAge = 18))

            suspend fun find(
                minAge: Int?,
                access: ContentAccess,
            ) = dao.findTrailers(user, movie, minAge, access, limit = 3).map { it.movieTitle }
            find(minAge = 6, ContentAccess.All) shouldBe listOf("family")
            find(minAge = 18, ContentAccess.All) shouldContainExactlyInAnyOrder listOf("family", "horror")
            find(minAge = null, ContentAccess(maxAge = 12)) shouldBe listOf("family")
            find(minAge = null, ContentAccess(libraryIds = emptySet())).shouldBeEmpty()
        }
    })
