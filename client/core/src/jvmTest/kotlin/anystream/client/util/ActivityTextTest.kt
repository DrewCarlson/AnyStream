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
package anystream.client.util

import anystream.models.ItemChangeKind
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.UserId
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.ItemChangeView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.ProblemGroupView
import anystream.models.api.TriggerView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

class ActivityTextTest :
    FunSpec({
        test("last changes say what happened and why") {
            ItemChangeView(ItemChangeKind.MATCHED, 0, RunCause.WATCHER, null, null, 1, "Dune").describe() shouldBe
                "Matched to Dune · folder watcher"
            ItemChangeView(ItemChangeKind.MANUALLY_MATCHED, 0, RunCause.USER, UserId("u"), "Alex", null, "Arrival").describe() shouldBe
                "Match chosen: Arrival · by Alex"
        }

        test("only the newest failures of each kind can be shown") {
            fun entry(
                id: Long,
                kind: ActivityKind,
                failed: Int = 1,
                result: ActivityResult = ActivityResult.DONE,
            ) = ActivityHistoryEntry(
                id = id,
                kind = kind,
                libraryName = "Movies",
                result = result,
                failed = failed,
                startedAt = Instant.fromEpochSeconds(0),
                finishedAt = Instant.fromEpochSeconds(0),
            )
            listOf(
                entry(6, ActivityKind.SCAN),
                entry(5, ActivityKind.PREVIEWS, failed = 0),
                entry(4, ActivityKind.PREVIEWS),
                entry(3, ActivityKind.LOUDNESS),
                entry(2, ActivityKind.PREVIEWS),
                entry(1, ActivityKind.LOUDNESS),
            ).withFailedFiles() shouldBe setOf(4L, 3L)
            entry(1, ActivityKind.SCAN, failed = 0, result = ActivityResult.CANCELLED).title shouldBe "Scan of Movies canceled"
        }

        test("a single title is named with its library") {
            val item =
                ActivityItem(
                    "Northbound",
                    "S1 · E2 · Pilot",
                    mediaKind = MediaKind.TV,
                    libraryName = "Anime",
                    state = ActivityItemState.DONE,
                )
            item.place shouldBe "TV · Anime"
            item.copy(libraryName = "TV").place shouldBe "TV"
            val start = Instant.fromEpochSeconds(0)
            val entry = ActivityHistoryEntry(
                id = 1,
                kind = ActivityKind.METADATA,
                result = ActivityResult.DONE,
                done = 1,
                startedAt = start,
                finishedAt = start,
            )
            entry.detail() shouldBe "1 title"
            entry.copy(itemCount = 1, item = item).detail() shouldBe "Northbound · S1 · E2 · Pilot · TV · Anime"
            // The others aren't known.
            entry.copy(done = 3, itemCount = 1, item = item).detail() shouldBe "3 titles"
            entry.copy(kind = ActivityKind.SCAN, libraryName = "Anime", added = 1, item = item).detail() shouldBe
                "Northbound · S1 · E2 · Pilot · 1 added"
        }

        test("downloads and imports say what they wait for") {
            fun task(
                kind: ActivityKind,
                waiting: ActivityWaitingReason? = null,
                left: Int? = null,
            ) = ActivityTask(
                id = "task",
                kind = kind,
                state = if (waiting == null) ActivityState.RUNNING else ActivityState.WAITING,
                total = left,
                waiting = waiting,
                startedAt = Instant.fromEpochSeconds(0),
            )
            task(ActivityKind.DOWNLOAD, left = 2).statusText { "10:00" } shouldBe "2 downloads left"
            task(ActivityKind.IMPORT, left = 1).statusText { "10:00" } shouldBe "1 download left"
            task(ActivityKind.IMPORT, ActivityWaitingReason.FILE_IN_USE).statusText { "10:00" } shouldBe
                "Waiting while a file is being played"
            task(ActivityKind.DOWNLOAD, ActivityWaitingReason.DOWNLOAD_CLIENT).statusText { "10:00" } shouldBe
                "The download client isn't responding"
        }

        test("every problem has wording and a fix that matches whether it blocks the file") {
            ProblemCode.entries.forEach { code ->
                code.text().title.isNotBlank() shouldBe true
                if (!code.retriable && code.blocking) (code.text().fix != ProblemFix.Retry) shouldBe true
            }
            ProblemCode.NO_MATCH.filesLabel(4) shouldBe "4 files not matched"
            ProblemCode.NO_MATCH.filesLabel(1) shouldBe "1 file not matched"
            ProblemCode.WAITING_FOR_DETAILS.filesLabel(2) shouldBe "2 files waiting for details"
        }

        test("the types of files that were left out are named, the most frequent ones first") {
            skippedFilesLabel(emptyMap()) shouldBe null
            skippedFilesLabel(mapOf("zip" to 1)) shouldBe "1 file with an unsupported type: zip"
            skippedFilesLabel(mapOf("mobi" to 4, "zip" to 14)) shouldBe "18 files with unsupported types: zip, mobi"
            skippedFilesLabel(mapOf("a" to 1, "b" to 1, "c" to 1, "d" to 1, "e" to 2, "f" to 1)) shouldBe
                "7 files with unsupported types: e, a, b, c and 2 more"
        }

        test("a retry is only announced with its time, as chosen titles aren't tried again automatically") {
            ("automatically" in ProblemCode.PROVIDER_UNAVAILABLE.text().explanation) shouldBe false
        }

        test("problems of files aren't problems of the scan, which can be long ago") {
            fun scan(
                code: ProblemCode?,
                itemsFailed: Int = 0,
                state: OperationStateView = OperationStateView.Partial,
            ) = OperationSummaryView(
                rootJobId = 1,
                kind = OperationKindView.SCAN,
                trigger = TriggerView.MANUAL,
                libraryId = LibraryId("library"),
                libraryName = "Movies",
                directoryId = null,
                targetPath = "/movies",
                state = state,
                startedAt = 1,
                completedAt = 2,
                totalDescendants = 9,
                pendingCount = 0,
                runningCount = 0,
                doneCount = 9,
                failedCount = itemsFailed,
                cancelledCount = 0,
                perStageProgress = emptyMap(),
                dominantStage = null,
                itemsAdded = 0,
                itemsFailed = itemsFailed,
                itemsSkipped = 0,
                lastError = code?.name,
                lastProblemCode = code,
            )
            scan(ProblemCode.PROVIDER_UNAVAILABLE, itemsFailed = 5).hasOwnProblem shouldBe false
            scan(ProblemCode.NO_MATCH, itemsFailed = 1, OperationStateView.Failed).hasOwnProblem shouldBe false
            scan(ProblemCode.IMAGE_FAILED).hasOwnProblem shouldBe false
            scan(null, state = OperationStateView.Completed).hasOwnProblem shouldBe false
            scan(null, state = OperationStateView.Failed).hasOwnProblem shouldBe true
            scan(ProblemCode.PATH_UNAVAILABLE, itemsFailed = 5).hasOwnProblem shouldBe true
            scan(ProblemCode.INTERNAL).hasOwnProblem shouldBe true
        }

        test("folders say which seasons are affected and what to do") {
            seasonsLabel(emptyList()) shouldBe null
            seasonsLabel(listOf(2)) shouldBe "Season 2"
            seasonsLabel(listOf(0)) shouldBe "Specials"
            seasonsLabel(listOf(5, 1, 2, 3, 0)) shouldBe "Seasons 1–3, 5 · Specials"

            fun group(
                kind: MediaKind,
                vararg problems: Pair<ProblemCode, Int>,
            ) = ProblemGroupView("Dark", LibraryId("library"), "Library", kind, files = 9, problems = mapOf(*problems))
            group(MediaKind.TV, ProblemCode.UNCERTAIN_MATCH to 1, ProblemCode.NO_MATCH to 8).nextStep() shouldBe "Choose the show"
            group(MediaKind.MOVIE, ProblemCode.UNCERTAIN_MATCH to 9).nextStep() shouldBe "Keep the matches or choose another title"
            group(MediaKind.TV, ProblemCode.PROVIDER_UNAVAILABLE to 9).nextStep() shouldBe "Try again"
        }

        test("metadata tells how many titles are left, or that only artwork is") {
            val task = ActivityTask("metadata", ActivityKind.METADATA, ActivityState.RUNNING, startedAt = Instant.fromEpochSeconds(0))
            task.statusText { "" } shouldBe "Updating artwork"
            task.copy(done = 2, total = 14).statusText { "" } shouldBe "12 titles left"
        }
    })
