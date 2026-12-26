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
package anystream.library.observability

import anystream.library.jobs.ItemProblemRow
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanState
import anystream.library.jobs.StageProgress
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.ProblemCode
import anystream.models.api.ItemProblemView
import anystream.models.api.ItemSummaryView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.StageProgressView
import anystream.models.api.TriggerView

fun StageProgress.toView(): StageProgressView = StageProgressView(total = total, done = done, running = running)

fun OperationSummaryRow.toView(): OperationSummaryView =
    OperationSummaryView(
        rootJobId = rootJobId.value,
        kind = kind.toView(),
        trigger = trigger.toView(),
        libraryId = libraryId,
        libraryName = libraryName,
        directoryId = directoryId,
        targetPath = targetPath,
        state = state.toView(),
        startedAt = startedAt,
        completedAt = completedAt,
        totalDescendants = totalDescendants,
        pendingCount = pendingCount,
        runningCount = runningCount,
        doneCount = doneCount,
        failedCount = failedCount,
        cancelledCount = cancelledCount,
        perStageProgress = perStageProgress.mapValues { it.value.toView() },
        dominantStage = dominantStage,
        itemsAdded = itemsAdded,
        itemsFailed = itemsFailed,
        itemsSkipped = itemsSkipped,
        lastError = lastError,
        filesTotal = filesTotal,
        filesProcessed = filesProcessed,
        itemsUpdated = itemsUpdated,
        itemsRemoved = itemsRemoved,
        discoveryComplete = discoveryComplete,
        backgroundTasks = backgroundTasks,
        diagnosticsAvailable = diagnosticsAvailable,
        cause = cause,
        requestedBy = requestedBy,
        lastProblemCode = lastProblemCode,
    )

fun OperationKind.toView(): OperationKindView =
    when (this) {
        OperationKind.SCAN -> OperationKindView.SCAN
        OperationKind.REFRESH_METADATA -> OperationKindView.REFRESH_METADATA
        OperationKind.REFETCH_IMAGES -> OperationKindView.REFETCH_IMAGES
        OperationKind.IDENTIFY -> OperationKindView.IDENTIFY
        OperationKind.OTHER -> OperationKindView.OTHER
    }

fun JobTrigger.toView(): TriggerView =
    when (this) {
        JobTrigger.MANUAL -> TriggerView.MANUAL
        JobTrigger.AUTO -> TriggerView.AUTO
    }

fun ItemSummaryRow.toView(libraryNames: Map<LibraryId, String>): ItemSummaryView =
    ItemSummaryView(
        mediaLinkId = mediaLinkId,
        libraryId = libraryId,
        libraryName = libraryId?.let(libraryNames::get),
        filePath = filePath,
        lifecycleState = lifecycleState,
        lifecycleUpdatedAt = lifecycleUpdatedAt,
        metadataId = metadataId,
        metadataTitle = metadataTitle,
        verbState = when {
            isWaitingForDetails -> anystream.models.api.ItemVerbState.WAITING
            processing -> anystream.models.api.ItemVerbState.IN_FLIGHT
            problems.any { it.code == ProblemCode.NO_MATCH } -> anystream.models.api.ItemVerbState.UNMATCHED
            problems.any { it.code.needsAttention } -> anystream.models.api.ItemVerbState.BROKEN
            lifecycleState == LifecycleState.READY -> anystream.models.api.ItemVerbState.HEALTHY
            else -> anystream.models.api.ItemVerbState.BROKEN
        },
        problems = problems.map(ItemProblemRow::toView),
    )

/** Like the condition of the same name for the database. */
private val ItemSummaryRow.isWaitingForDetails: Boolean
    get() = lifecycleState != LifecycleState.READY &&
        problems.any { it.code == ProblemCode.WAITING_FOR_DETAILS } &&
        problems.none { it.code.needsAttention }

fun ItemProblemRow.toView(): ItemProblemView =
    ItemProblemView(
        id = id,
        mediaLinkId = mediaLinkId,
        stage = stage,
        target = target,
        code = code,
        message = message,
        retryAt = retryAt,
        firstAt = firstAt,
        lastAt = lastAt,
        cause = cause,
        runId = runId?.value,
    )

fun ScanState.toView(): OperationStateView =
    when (this) {
        ScanState.Running -> OperationStateView.Running
        ScanState.Completed -> OperationStateView.Completed
        ScanState.Failed -> OperationStateView.Failed
        ScanState.Cancelled -> OperationStateView.Cancelled
        ScanState.Partial -> OperationStateView.Partial
    }
