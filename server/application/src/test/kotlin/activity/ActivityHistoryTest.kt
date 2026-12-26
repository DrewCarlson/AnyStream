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
package anystream.activity

import anystream.db.ActivityHistoryDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ActivityHistoryTest :
    FunSpec({
        val db by bindTestDatabase()
        val history by bindForTest({ ActivityHistory(ActivityHistoryDao(db)) })
        val start = Instant.fromEpochSeconds(1_800_000_000)

        fun createEntry(
            minute: Int,
            result: ActivityResult = ActivityResult.DONE,
        ) = ActivityHistoryEntry(
            id = 0,
            kind = ActivityKind.METADATA,
            result = result,
            done = 2,
            startedAt = start + minute.minutes,
            finishedAt = start + (minute + 1).minutes,
        )

        test("pages contain the newest entries first") {
            repeat(25) { history.add(createEntry(it)) }
            val first = history.find()
            first.entries.map { it.startedAt } shouldBe (24 downTo 5).map { start + it.minutes }
            val second = history.find(first.nextBefore)
            second.entries.size shouldBe 5
            second.nextBefore.shouldBeNull()
        }

        test("each change of an entry has another time") {
            history.changedAt.value.shouldBeNull()
            history.add(createEntry(0))
            val added = history.changedAt.value.shouldNotBeNull()
            history.addAutomatic("metadata", createEntry(1), maxPause = 10.minutes)
            val addedNext = history.changedAt.value.shouldNotBeNull()
            history.addAutomatic("metadata", createEntry(3), maxPause = 10.minutes)
            val continued = history.changedAt.value.shouldNotBeNull()
            (added < addedNext && addedNext < continued) shouldBe true
        }

        test("automatic work shortly after the last one continues its entry") {
            history.addAutomatic("metadata", createEntry(0), maxPause = 10.minutes)
            history.addAutomatic("metadata", createEntry(5), maxPause = 10.minutes)
            history.addAutomatic("scan:movies", createEntry(6), maxPause = 10.minutes)
            history.addAutomatic("metadata", createEntry(30), maxPause = 10.minutes)
            history.addAutomatic("metadata", createEntry(32, ActivityResult.FAILED), maxPause = 10.minutes)
            val entries = history.find().entries.filter { it.done == 4 }
            entries.single().run {
                startedAt shouldBe start
                finishedAt shouldBe start + 6.minutes
            }
            history.find().entries.size shouldBe 4
        }
    })
