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

import anystream.models.MediaType
import anystream.models.TitleAliasRow
import anystream.models.TitleSearchInfoRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class TitleSearchDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        test("names of all movies or all shows") {
            val library = TestLibrary(db)
            val dao = TitleSearchDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            library.addMovie("other", hasFile = false)
            val show = library.addShow("show", mapOf(1 to 2), airedAt = ACQUISITION_TIME)
            db.replaceTitleSearch(TitleSearchInfoRow(movie), listOf(TitleAliasRow(movie, "Movie Name"), TitleAliasRow(movie, "Name")))
            db.replaceTitleSearch(TitleSearchInfoRow(show), listOf(TitleAliasRow(show, "Show Name")))

            dao.findAllNames(MediaType.MOVIE).map { it.id.value to it.title } shouldContainExactlyInAnyOrder
                listOf("movie" to "movie", "other" to "other")
            dao.findAllNames(MediaType.TV_SHOW).single().run {
                id shouldBe show
                originalTitle.shouldBeNull()
            }
            dao.findAllNames(MediaType.TV_EPISODE).map { it.firstAvailableAt }.toSet() shouldBe setOf(ACQUISITION_TIME)
            dao.findAllAliases(MediaType.MOVIE).map { it.title } shouldContainExactlyInAnyOrder listOf("Movie Name", "Name")
            dao.findAllAliases(MediaType.TV_SHOW).single().metadataId shouldBe show
            dao.findAllAliases(MediaType.TV_SEASON).shouldBeEmpty()
        }
    })
