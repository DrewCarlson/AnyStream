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

import anystream.db.tables.references.USER_HOME_LAYOUT
import anystream.models.UserId
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private fun collection(id: String) = PinnedRowId(PinnedRowType.COLLECTION, id)

class HomeLayoutDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val layouts by bindForTest({ HomeLayoutDao(db) })
        val usual = HomeRowType.entries.map(HomeRowType::id)

        suspend fun ids(user: UserId) = layouts.find(user).map(HomeRow::id)

        test("ids of added rows name what they show") {
            PinnedRowId.parse("collection:a:b") shouldBe collection("a:b")
            PinnedRowId.parse(collection("a").toString()) shouldBe collection("a")
            listOf("collection", "collection:", "collection: ", "person:a", "watchlist", "", "library:${"a".repeat(65)}").forEach {
                PinnedRowId.parse(it).shouldBeNull()
            }
        }

        test("added rows follow the personal ones in the order they were added") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            layouts.pin(user, collection("a")) shouldBe true
            layouts.pin(user, PinnedRowId(PinnedRowType.LIBRARY, "b")) shouldBe true
            layouts.pin(user, collection("a")) shouldBe true
            ids(user) shouldContainExactly usual.take(2) + listOf("collection:a", "library:b") + usual.drop(2)
            layouts.find(user).filter(HomeRow::isPinned) shouldContainExactly listOf(HomeRow("collection:a"), HomeRow("library:b"))
            ids(other) shouldContainExactly usual

            layouts.unpin(user, setOf(collection("a"), collection("unknown")))
            ids(user) shouldContainExactly usual.take(2) + "library:b" + usual.drop(2)
        }

        test("saving the order neither adds nor removes rows") {
            val user = library.addUser("user")
            listOf("a", "b").forEach { layouts.pin(user, collection(it)) }
            val shown = layouts.find(user)

            // Another device added b and removed c in the meantime.
            val saved = layouts.save(user, listOf(HomeRow("collection:c")) + shown.filterNot { it.id == "collection:b" }.reversed())
            saved.map(HomeRow::id) shouldContainExactly usual.drop(2).reversed() + listOf("collection:a", "collection:b") +
                usual.take(2).reversed()
            layouts.find(user) shouldBe saved
        }

        test("a hidden row that an older app doesn't know stays hidden at its place") {
            val user = library.addUser("user")
            val rows = layouts.find(user).reversed().map { it.copy(isHidden = it.id == usual[2]) }
            layouts.save(user, rows)
            layouts.save(user, rows.filterNot(HomeRow::isHidden)) shouldContainExactly rows
        }

        test("adding a hidden row shows it again") {
            val user = library.addUser("user")
            layouts.pin(user, collection("a"))
            layouts.save(user, layouts.find(user).map { it.copy(isHidden = it.isPinned) })
            layouts.find(user).single(HomeRow::isHidden).id shouldBe "collection:a"
            layouts.pin(user, collection("a")) shouldBe true
            layouts.find(user).none(HomeRow::isHidden) shouldBe true
        }

        test("the number of added rows is limited") {
            val user = library.addUser("user")
            repeat(PinnedRowId.MAX_COUNT) { layouts.pin(user, collection("$it")) shouldBe true }
            layouts.pin(user, collection("more")) shouldBe false
            layouts.pin(user, collection("0")) shouldBe true
            layouts.find(user).count(HomeRow::isPinned) shouldBe PinnedRowId.MAX_COUNT
            layouts.unpin(user, setOf(collection("0")))
            layouts.pin(user, collection("more")) shouldBe true
        }

        test("a new kind of recently added titles is next to the others and only hidden with all of them") {
            val recent = listOf("movies", "tv", "music", "books").map { "recently-added-$it" }

            suspend fun findStored(
                name: String,
                hidden: List<String>,
            ): List<HomeRow> {
                val user = library.addUser(name)
                val stored = (recent + "watchlist").joinToString { """{"id":"$it","isHidden":${it in hidden}}""" }
                db
                    .insertInto(USER_HOME_LAYOUT)
                    .set(USER_HOME_LAYOUT.USER_ID, user)
                    .set(USER_HOME_LAYOUT.ROWS, "[$stored]")
                    .execute()
                return layouts.find(user)
            }

            val some = findStored("some", recent.take(3))
            some.map(HomeRow::id).run { this[indexOf("recently-added-music") + 1] } shouldBe "recently-added-audiobooks"
            some.filter(HomeRow::isHidden).map(HomeRow::id) shouldContainExactly recent.take(3)
            findStored("all", recent).filter(HomeRow::isHidden).map(HomeRow::id) shouldContainExactly
                recent.take(3) + "recently-added-audiobooks" + recent.last()
        }

        test("the row to continue listening is next to the others that continue something") {
            suspend fun findStored(vararg rows: String): List<String> {
                val user = library.addUser(rows.joinToString())
                db
                    .insertInto(USER_HOME_LAYOUT)
                    .set(USER_HOME_LAYOUT.USER_ID, user)
                    .set(USER_HOME_LAYOUT.ROWS, rows.joinToString(prefix = "[", postfix = "]") { """{"id":"$it"}""" })
                    .execute()
                // Other rows are missing too and fill the gaps.
                return ids(user).filter { it in rows || it == HomeRowType.CONTINUE_LISTENING.id }
            }
            findStored("continue-watching", "continue-reading", "watchlist") shouldContainExactly
                listOf("continue-watching", "continue-listening", "continue-reading", "watchlist")
            findStored("continue-watching", "watchlist", "collection:a") shouldContainExactly
                listOf("continue-watching", "watchlist", "continue-listening", "collection:a")
            findStored("watchlist", "continue-listening", "continue-watching") shouldContainExactly
                listOf("watchlist", "continue-listening", "continue-watching")
        }

        test("stored rows that nobody knows are left out") {
            val user = library.addUser("user")
            val stored = """[{"id":"person:a"},{"id":"playlist:"},{"id":"playlist:a","isHidden":true},{"id":"watchlist"}]"""
            db
                .insertInto(USER_HOME_LAYOUT)
                .set(USER_HOME_LAYOUT.USER_ID, user)
                .set(USER_HOME_LAYOUT.ROWS, stored)
                .execute()
            layouts.find(user).single(HomeRow::isPinned) shouldBe HomeRow("playlist:a", isHidden = true)
            ids(user) shouldContainExactly listOf(usual.first(), "playlist:a") + usual.drop(1)
        }
    })
