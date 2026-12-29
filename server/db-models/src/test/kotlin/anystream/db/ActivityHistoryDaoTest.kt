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

import anystream.db.tables.references.ACTIVITY_HISTORY_ITEM
import anystream.models.MediaKind
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ActivityHistoryDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val dao by bindForTest({ ActivityHistoryDao(db) })
        val start = Instant.fromEpochMilliseconds(1_800_000_000_000)

        fun createEntry(finishedAt: Instant = start) =
            ActivityHistoryEntry(
                id = 0,
                kind = ActivityKind.SCAN,
                libraryName = "Movies",
                result = ActivityResult.DONE,
                done = 20,
                added = 12,
                removed = 1,
                startedAt = finishedAt - 1.minutes,
                finishedAt = finishedAt,
            )

        test("entries are found in pages, the newest first") {
            val ids = (1..5).map { dao.add(createEntry(start + it.minutes)) }
            dao.find(2).map { it.id } shouldBe listOf(ids[4], ids[3])
            dao.find(10, before = ids[3]).map { it.id } shouldBe listOf(ids[2], ids[1], ids[0])
            dao.find(1).single() shouldBe createEntry(start + 5.minutes).copy(id = ids[4])
        }

        test("an entry can take the place of an earlier one") {
            val id = dao.add(createEntry())
            val newId = dao.add(createEntry(start + 1.minutes), replacedId = id)
            dao.find(10).map { it.id } shouldBe listOf(newId)
        }

        fun createItem(
            title: String,
            minute: Int = 0,
            state: ActivityItemState = ActivityItemState.DONE,
        ) = ActivityItem(title, "S1 · E2", "$title.mkv", MediaKind.TV, "TV", state, finishedAt = start + minute.minutes)

        test("an entry has the items of those that it replaces, each only once") {
            val first = dao.add(createEntry(), items = listOf(createItem("a"), createItem("b")))
            dao.find(1).single().run { itemCount to item } shouldBe (2 to null)
            val again = createItem("a", minute = 2, state = ActivityItemState.FAILED)
            val id = dao.add(createEntry(start + 1.minutes), replacedId = first, items = listOf(again))
            dao.findItems(id) shouldBe listOf(again, createItem("b"))
            dao.findItems(first).shouldBeEmpty()

            val single = dao.add(createEntry(start + 2.minutes), items = listOf(createItem("c")))
            dao.find(10).map { it.itemCount to it.item } shouldBe listOf(1 to createItem("c"), 2 to null)
            db.execute("DELETE FROM activity_history WHERE id = ?", single)
            db.fetchCount(ACTIVITY_HISTORY_ITEM) shouldBe 2
        }

        test("the last items of an entry are kept, and what failed") {
            val items = List(MAX_ACTIVITY_ITEMS + 10) {
                createItem(
                    "$it",
                    minute = it,
                    state = if (it ==
                        0
                    ) {
                        ActivityItemState.FAILED
                    } else {
                        ActivityItemState.DONE
                    },
                )
            }
            val kept = dao.findItems(dao.add(createEntry(), items = items))
            kept.size shouldBe MAX_ACTIVITY_ITEMS
            kept.first() shouldBe items.first()
            kept[1] shouldBe items.last()
        }

        test("only the last 200 of the last 30 days are kept") {
            dao.add(createEntry(start - 31.days))
            dao.add(createEntry(start - 29.days))
            dao.add(createEntry())
            dao.find(10).size shouldBe 2
            repeat(200) { dao.add(createEntry(start + 1.minutes)) }
            dao.find(500).let { entries ->
                entries.size shouldBe 200
                entries.all { it.finishedAt == start + 1.minutes } shouldBe true
            }
        }
    })
