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

import anystream.commands.JobId
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanState
import anystream.models.LibraryId
import anystream.models.RunCause
import kotlin.time.Instant

internal val RUN_START = Instant.fromEpochSeconds(1_800_000_000)

/** A run of the library "Movies" that started at [RUN_START]. */
internal fun createRun(
    id: Long,
    kind: OperationKind = OperationKind.SCAN,
    files: Int = 0,
    processed: Int = 0,
    isDiscovered: Boolean = true,
    cause: RunCause = RunCause.SYSTEM,
    state: ScanState = ScanState.Running,
    done: Int = 0,
    added: Int = 0,
) = OperationSummaryRow(
    rootJobId = JobId(id),
    kind = kind,
    trigger = JobTrigger.AUTO,
    libraryId = LibraryId("movies"),
    libraryName = "Movies",
    directoryId = null,
    targetPath = "/movies",
    state = state,
    startedAt = RUN_START.toEpochMilliseconds(),
    completedAt = RUN_START.toEpochMilliseconds().takeIf { state != ScanState.Running },
    totalDescendants = 1,
    pendingCount = 0,
    runningCount = if (state == ScanState.Running) 1 else 0,
    doneCount = done,
    failedCount = 0,
    cancelledCount = 0,
    perStageProgress = emptyMap(),
    dominantStage = null,
    itemsAdded = added,
    itemsFailed = 0,
    itemsSkipped = 0,
    lastError = null,
    filesTotal = files,
    filesProcessed = processed,
    discoveryComplete = isDiscovered,
    cause = cause,
)
