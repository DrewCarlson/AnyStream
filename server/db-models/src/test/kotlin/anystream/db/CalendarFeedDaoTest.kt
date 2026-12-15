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

import anystream.db.tables.references.CALENDAR_FEED
import anystream.db.tables.references.USER
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull

class CalendarFeedDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val feeds by bindForTest({ CalendarFeedDao(db) })

        test("a new token replaces the one before") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            feeds.findToken(user) shouldBe null
            feeds.save(user, "first")
            feeds.save(other, "other")
            feeds.save(user, "second")
            feeds.findToken(user) shouldBe "second"
            feeds.findUser("first") shouldBe null
            feeds.findUser("second") shouldBe user
            feeds.delete(user)
            feeds.findUser("second") shouldBe null
            feeds.findUser("other") shouldBe other
        }

        test("nothing is left of a deleted user") {
            feeds.save(library.addUser("user"), "token")
            db.deleteFrom(USER).awaitFirstOrNull()
            db.fetchCount(CALENDAR_FEED) shouldBe 0
        }
    })
