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
package anystream.components.activity

import androidx.compose.runtime.Composable
import anystream.client.util.activeScan
import anystream.client.util.filesLabel
import anystream.client.util.hasOwnProblem
import anystream.client.util.label
import anystream.client.util.skippedFilesLabel
import anystream.client.util.text
import anystream.components.media.count
import anystream.models.ProblemCode
import anystream.models.api.FolderView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.util.relativeTimeAgo
import org.jetbrains.compose.web.dom.*

/**
 * Only a scan or file matching changes the status of a folder.
 *
 * @param showsProgress Whether the progress isn't shown elsewhere, like for the whole library.
 * @param onCancel Null for those who can't cancel a single run, like [onOpenTasks].
 */
@Composable
fun FolderCard(
    folder: FolderView,
    onOpen: (() -> Unit)? = null,
    onRescan: () -> Unit,
    onCancel: (() -> Unit)?,
    showsProgress: Boolean = true,
    onOpenTasks: ((OperationSummaryView) -> Unit)? = null,
    onOpenProblem: (ProblemCode) -> Unit = {},
) {
    val active = folder.activeScan
    val scan = folder.latestScan
    val needsAttention = folder.brokenCount + folder.unmatchedCount
    val (status, tone, icon) = when {
        active != null -> Triple(active.statusText, "active", "bi-arrow-repeat")
        needsAttention > 0 -> Triple("Needs attention", "warning", "bi-exclamation-circle")
        scan?.state == OperationStateView.Failed -> Triple("Scan failed", "error", "bi-exclamation-circle")
        scan?.state == OperationStateView.Cancelled -> Triple("Scan canceled", "muted", "bi-dash-circle")
        folder.lastScanCompletedAt == null -> Triple("Not scanned", "muted", "bi-clock")
        else -> Triple("Checked", "success", "bi-check2-circle")
    }
    Div({ classes("as-folder-status", "tone-$tone") }) {
        Div({ classes("as-folder-status-heading") }) {
            Div({ classes("as-folder-status-icon") }) { BiIcon("bi-folder2") }
            Div({ classes("as-folder-status-location") }) {
                if (onOpen != null) {
                    Button({
                        classes("as-folder-status-name")
                        onClick { onOpen() }
                    }) {
                        Text(folder.path.trimEnd('/').substringAfterLast('/'))
                        BiIcon("bi-chevron-right")
                    }
                } else {
                    Div({ classes("as-folder-status-name") }) { Text(folder.path.trimEnd('/').substringAfterLast('/')) }
                }
                Div({ classes("as-folder-status-path") }) { Text(folder.path) }
            }
            Span({ classes("as-scan-status", "tone-$tone") }) {
                BiIcon(icon)
                Text(status)
            }
        }
        if (folder.itemsCount > 0) {
            Div({ classes("as-folder-status-metrics") }) {
                Span { Text("${folder.readyCount} of ${folder.itemsCount} files ready") }
                if (folder.unmatchedCount > 0) Span({ classes("tone-unmatched") }) { Text("${folder.unmatchedCount} unmatched") }
                if (folder.brokenCount > 0) Span({ classes("tone-broken") }) { Text(count(folder.brokenCount, "error")) }
            }
        }
        if (active != null && showsProgress) {
            Div({
                classes("as-folder-status-progress")
                attr("role", "status")
            }) { ActiveOperationDetail(active) }
        } else if (active == null) {
            Div({ classes("as-folder-status-result") }) {
                val result = buildList {
                    if (scan != null) {
                        if (scan.itemsAdded > 0) add("${scan.itemsAdded} added")
                        if (scan.itemsUpdated > 0) add("${scan.itemsUpdated} updated")
                        if (scan.itemsRemoved > 0) add("${scan.itemsRemoved} removed")
                        if (scan.itemsSkipped > 0) add("${scan.itemsSkipped} unchanged")
                    }
                }
                Text(folder.lastScanCompletedAt?.let { "Checked ${relativeTimeAgo(it)}" } ?: "Scan this folder to find media files.")
                scan?.let { Text(" · ${it.cause.label()}") }
                if (result.isNotEmpty()) Text(" · " + result.joinToString(" · "))
            }
            scan?.takeIf { it.hasOwnProblem }?.lastError?.let { error ->
                Div({ classes("as-folder-status-error") }) { Text(runProblem(scan.lastProblemCode, error)) }
            }
        }
        skippedFilesLabel(folder.skippedTypes)?.let { Div({ classes("as-folder-status-result") }) { Text(it) } }
        folder.problemCounts
            .filterKeys { it.needsAttention }
            .entries
            .sortedByDescending { it.value }
            .forEach { (code, count) ->
                Button({
                    classes("as-folder-status-problem")
                    if (code.blocking) classes("blocking")
                    onClick { onOpenProblem(code) }
                }) { Text(code.filesLabel(count)) }
            }
        folder.problemCounts[ProblemCode.WAITING_FOR_DETAILS]?.let { count ->
            Div({ classes("as-folder-status-result") }) { Text(ProblemCode.WAITING_FOR_DETAILS.filesLabel(count)) }
        }
        folder.operationErrors.filter { it.hasOwnProblem }.forEach { operation ->
            Div({ classes("as-folder-status-error") }) {
                Text("${operation.kind.label()}: ${runProblem(operation.lastProblemCode, operation.lastError.orEmpty())}")
            }
        }
        if (active != null && onOpenTasks == null && onCancel == null) return@Div
        Div({ classes("as-folder-status-actions") }) {
            if (active != null) {
                if (onOpenTasks != null) {
                    Button({
                        classes("as-btn-secondary")
                        onClick { onOpenTasks(active) }
                    }) { Text("Run details") }
                }
                if (onCancel != null) {
                    Button({
                        classes("as-btn-secondary")
                        attr("title", "Cancel")
                        onClick { onCancel() }
                    }) { Text("Cancel") }
                }
            } else {
                Button({
                    classes("as-btn-secondary")
                    attr("title", "Scan folder")
                    onClick { onRescan() }
                }) {
                    BiIcon("bi-arrow-clockwise")
                    Text("Scan folder")
                }
            }
        }
    }
}

private val OperationSummaryView.statusText: String
    get() = when {
        completedAt != null && backgroundTasks > 0 -> "Updating artwork"
        kind == OperationKindView.SCAN -> "Scanning"
        else -> "Matching files"
    }

@Composable
private fun ActiveOperationDetail(op: OperationSummaryView) {
    Div({ classes("as-folder-card-op-line") }) { Text(progressText(op)) }
    if (op.discoveryComplete && op.filesTotal > 0 && op.backgroundTasks == 0) {
        val pct = (op.filesProcessed * 100.0 / op.filesTotal).coerceIn(0.0, 100.0)
        Div({ classes("as-folder-card-progress") }) {
            Div({
                classes("as-folder-card-progress-fill")
                attr("style", "width: ${pct.toInt()}%;")
            })
        }
    }
}

private fun progressText(op: OperationSummaryView): String =
    when {
        !op.discoveryComplete -> "Finding files…"
        op.state != OperationStateView.Running -> "Files processed"
        op.filesTotal > 0 -> "${op.filesProcessed} of ${op.filesTotal} files processed"
        else -> op.kind.label() + "…"
    }

private fun runProblem(
    code: ProblemCode?,
    message: String,
): String = code?.let { "${it.text().title}: $message" } ?: message
