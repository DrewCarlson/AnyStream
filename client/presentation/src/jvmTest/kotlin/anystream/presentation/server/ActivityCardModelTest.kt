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
package anystream.presentation.server

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.ProblemCode
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ProblemGroupView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

class ActivityCardModelTest :
    FunSpec({
        val epoch = Instant.fromEpochSeconds(0)
        val running = ActivityTask(
            id = "scan",
            kind = ActivityKind.SCAN,
            state = ActivityState.RUNNING,
            libraryName = "Movies",
            done = 1,
            total = 2,
            startedAt = epoch,
        )

        fun waiting(id: String) = running.copy(id = id, state = ActivityState.WAITING)

        fun card(vararg tasks: ActivityTask) = ActivityCardModel(ActivitySnapshot(1, tasks.toList()))

        test("what runs is above what waits, and only a few are shown") {
            val card = card(waiting("a"), running, waiting("b"), waiting("c"), waiting("d"))
            card.tasks.map { it.id } shouldBe listOf("scan", "a", "b")
            card.moreLabel shouldBe "2 more waiting"
            card.summary shouldBe "1 running · 4 waiting"
            card(running, running, running, running).moreLabel shouldBe "1 more"
        }

        test("a single task needs no summary") {
            card(running).run {
                summary.shouldBeNull()
                moreLabel.shouldBeNull()
                isQuiet shouldBe false
                spokenText(tasks.single()) { "" } shouldBe "Scanning Movies, running"
                spokenText shouldBe "Activity"
            }
        }

        test("it tells when nothing is to do, is paused or needs attention") {
            card().run {
                isQuiet shouldBe true
                spokenText shouldBe "Activity. Up to date"
            }
            ActivityCardModel(ActivitySnapshot(1, isPaused = true)).spokenText shouldBe "Activity. Background work is paused"
            ActivityCardModel(ActivitySnapshot(1, attentionCount = 14)).run {
                isQuiet shouldBe false
                attention shouldBe "14 files need attention"
            }
        }

        test("what is shown next to it isn't said twice") {
            ActivityCardModel(ActivitySnapshot(1, attentionCount = 14), showsAttention = false, needsAttention = true).run {
                attention.shouldBeNull()
                isQuiet shouldBe true
                quietTitle shouldBe "Nothing is running"
                quietDetail.shouldBeNull()
                spokenText shouldBe "Activity. Nothing is running"
            }
            ActivityCardModel(ActivitySnapshot(1, isPaused = true), needsAttention = true).quietTitle shouldBe "Background work is paused"
        }

        test("the last task tells what it did") {
            val entry = ActivityHistoryEntry(
                id = 1,
                kind = ActivityKind.SCAN,
                libraryName = "Movies",
                result = ActivityResult.DONE,
                done = 20,
                added = 12,
                startedAt = epoch,
                finishedAt = epoch,
            )
            ActivityCardModel(ActivitySnapshot(1), last = entry).lastLabel shouldBe "Scanned Movies · 12 added"
        }

        test("the reason is what is wrong with most files") {
            fun group(problems: Map<ProblemCode, Int>) =
                ProblemGroupView(
                    name = "Title",
                    libraryId = LibraryId("movies"),
                    libraryName = "Movies",
                    mediaKind = MediaKind.MOVIE,
                    files = problems.values.sum(),
                    problems = problems,
                )
            attentionReason(emptyList()).shouldBeNull()
            val groups = listOf(
                group(mapOf(ProblemCode.UNCERTAIN_MATCH to 3, ProblemCode.IMAGE_FAILED to 90)),
                group(mapOf(ProblemCode.NO_MATCH to 2)),
                group(mapOf(ProblemCode.NO_MATCH to 2)),
            )
            attentionReason(groups) shouldBe "Not matched · Match may be wrong"
        }
    })
