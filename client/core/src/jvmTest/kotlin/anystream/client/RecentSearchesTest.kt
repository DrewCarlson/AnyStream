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
package anystream.client

import anystream.client.api.InMemoryDataStore
import anystream.models.UserId
import anystream.models.UserPublic
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

class RecentSearchesTest :
    FunSpec({
        test("the last eight searches are kept for each user, the newest first") {
            val session = SessionManager(InMemoryDataStore()).apply { writeUser(UserPublic(UserId("a"), "a", "A")) }
            val searches = RecentSearches(InMemoryDataStore(), session)
            searches.read().shouldBeEmpty()
            (1..9).forEach { searches.add("Film $it") }
            searches.add("film 3")
            searches.read() shouldBe listOf("film 3", "Film 9", "Film 8", "Film 7", "Film 6", "Film 5", "Film 4", "Film 2")

            session.writeUser(UserPublic(UserId("b"), "b", "B"))
            searches.read().shouldBeEmpty()
            searches.clear()
            session.writeUser(UserPublic(UserId("a"), "a", "A"))
            searches.read().size shouldBe 8
            searches.clear()
            searches.read().shouldBeEmpty()
        }
    })
