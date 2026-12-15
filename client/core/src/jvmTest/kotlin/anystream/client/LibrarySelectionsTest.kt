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
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class LibrarySelectionsTest :
    FunSpec({
        val user = UserId("user")
        val movies = LibraryId("movies")

        test("every user has their own selection for each library") {
            val store = InMemoryDataStore()
            val selections = LibrarySelections(store)
            val selection = LibrarySelection(LibraryQuery(LibrarySort.LAST_WATCHED, isHdr = true))
            selections.save(user, movies, selection)
            selections.save(null, movies, LibrarySelection(showsGroups = true))

            LibrarySelections(store).find(user, movies) shouldBe selection
            listOf(UserId("other") to movies, user to LibraryId("shows"), null to movies).forEach { (otherUser, library) ->
                selections.find(otherUser, library) shouldBe LibrarySelection()
            }
            selections.save(user, movies, LibrarySelection())
            selections.find(user, movies) shouldBe LibrarySelection()
        }

        test("only the latest selections are kept") {
            val selections = LibrarySelections(InMemoryDataStore())
            val selection = LibrarySelection(showsGroups = true)
            repeat(101) { selections.save(user, LibraryId("$it"), selection) }
            listOf("0", "1", "100").map { selections.find(user, LibraryId(it)) } shouldBe listOf(LibrarySelection(), selection, selection)
        }

        test("an order of a newer version is read as the title") {
            json.decodeFromString<LibraryQuery>("""{"sort":"SMELL","watched":true}""") shouldBe LibraryQuery(watched = true)
            val query = LibraryQuery(LibrarySort.EPISODE_ADDED)
            json.decodeFromString<LibraryQuery>(json.encodeToString(query)) shouldBe query
        }
    })
