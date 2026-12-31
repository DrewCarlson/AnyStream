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

import anystream.db.tables.references.TITLE_CAST_REQUEST
import anystream.models.TitleSearchInfoRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class TitleCastDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val now = ACQUISITION_TIME

        fun findWaiting() = db.fetch(TITLE_CAST_REQUEST).map { it.metadataId.value }

        test("what was requested again meanwhile stays as it is") {
            val movie = TestLibrary(db).addMovie("movie", hasFile = false)
            val dao = TitleCastDao(db)
            dao.request(movie, now)
            dao.postpone(dao.findDue(now).shouldNotBeNull(), now + 1.minutes)
            dao.findDue(now).shouldBeNull()
            val old = dao.findDue(now + 1.minutes).shouldNotBeNull()
            old.attempts shouldBe 1

            dao.request(movie, now + 2.minutes)
            dao.finish(old)
            dao.postpone(old, now + 1.hours)
            val new = dao.findDue(now + 2.minutes).shouldNotBeNull()
            new.attempts shouldBe 0
            dao.finish(new)
            findWaiting().shouldBeEmpty()
            // The title can also be gone.
            dao.postpone(new, now + 1.hours)
            findWaiting().shouldBeEmpty()
        }

        test("all anime with a file are requested, also those that a person has chosen") {
            val library = TestLibrary(db)
            val search = TitleSearchDao(db)
            val titles = listOf(
                library.addMovie("anime"),
                library.addMovie("chosen"),
                library.addMovie("refused"),
                library.addMovie("wanted", hasFile = false),
                library.addShow("show", mapOf(1 to 1)),
            )
            library.addMovie("other")
            titles.filter { it.value != "chosen" }.forEach {
                db.replaceTitleSearch(TitleSearchInfoRow(it, providerIsAnime = true), emptyList())
            }
            search.chooseAnime(titles[1], true)
            search.chooseAnime(titles[2], false)
            val dao = TitleCastDao(db)
            titles.forEach { dao.delete(it) }
            dao.requestAll(now)
            findWaiting() shouldContainExactlyInAnyOrder listOf("anime", "chosen", "show")
        }

        test("only anime wait after a person has chosen") {
            val movie = TestLibrary(db).addMovie("movie")
            db.replaceTitleSearch(TitleSearchInfoRow(movie, providerIsAnime = true), emptyList())
            val search = TitleSearchDao(db)
            search.chooseAnime(movie, true)
            findWaiting() shouldBe listOf("movie")
            search.chooseAnime(movie, false)
            findWaiting().shouldBeEmpty()
            // By what the metadata says.
            search.chooseAnime(movie, null)
            findWaiting() shouldBe listOf("movie")
        }
    })
