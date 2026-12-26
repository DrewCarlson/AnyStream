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
import anystream.client.util.filesLabel
import anystream.client.util.hasOwnProblem
import anystream.client.util.label
import anystream.client.util.skippedFilesLabel
import anystream.client.util.text
import anystream.components.media.count
import anystream.models.ProblemCode
import anystream.models.api.FolderView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.util.relativeTimeAgo
import org.jetbrains.compose.web.dom.*

@Composable
fun FolderCard(
    folder: FolderView,
    onOpen: (() -> Unit)? = null,
    onRescan: () -> Unit,
    onCancel: () -> Unit,
    onOpenTasks: (OperationSummaryView) -> Unit = {},
    onOpenProblem: (anystream.models.ProblemCode) -> Unit = {},
) {
    val active = folder.activeOperation
    val scan = folder.latestScan
    val needsAttention = folder.brokenCount + folder.unmatchedCount
    val (status, tone, icon) = when {
        active != null -> Triple(active.kind.label(), "active", "bi-arrow-repeat")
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
        Div({ classes("as-folder-status-metrics") }) {
            Span { Text("${folder.readyCount} of ${folder.itemsCount} files ready") }
            if (folder.unmatchedCount > 0) Span({ classes("tone-unmatched") }) { Text("${folder.unmatchedCount} unmatched") }
            if (folder.brokenCount > 0) Span({ classes("tone-broken") }) { Text(count(folder.brokenCount, "error")) }
        }
        if (active != null) {
            Div({
                classes("as-folder-status-progress")
                attr("role", "status")
            }) { ActiveOperationDetail(active) }
        } else {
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
        Div({ classes("as-folder-status-actions") }) {
            if (active != null) {
                Button({
                    classes("as-btn-secondary")
                    onClick { onOpenTasks(active) }
                }) { Text("Run details") }
                Button({
                    classes("as-btn-secondary")
                    attr("title", "Cancel")
                    onClick { onCancel() }
                }) { Text("Cancel") }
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

@Composable
fun LibraryReadiness(folders: List<FolderView>) {
    val total = folders.sumOf { it.itemsCount }
    val ready = folders.sumOf { it.readyCount }
    val issues = folders.sumOf { it.unmatchedCount + it.brokenCount }
    val active = folders.count { it.activeOperation != null }
    val checked = folders.count {
        it.lastScanCompletedAt != null && it.latestScan?.state !in setOf(OperationStateView.Failed, OperationStateView.Cancelled)
    }
    val failed = folders.count { it.latestScan?.hasOwnProblem == true }
    val problems = folders
        .flatMap { it.problemCounts.entries }
        .filter { it.key.needsAttention }
        .groupBy({ it.key }, { it.value })
        .mapValues { it.value.sum() }
    val cancelled = folders.count { it.latestScan?.state == OperationStateView.Cancelled }
    val pending = (total - ready - issues).coerceAtLeast(0)
    val waiting = minOf(pending, folders.sumOf { it.problemCounts[ProblemCode.WAITING_FOR_DETAILS] ?: 0 })
    val title = when {
        folders.isEmpty() -> "Add a folder to get started"
        active > 0 -> "Processing $active of ${folders.size} folders"
        issues > 0 -> filesNeedAttention(issues)
        failed > 0 -> if (failed == 1) "1 folder needs a new scan" else "$failed folders need a new scan"
        cancelled > 0 -> "Scan canceled · some folders still need checking"
        checked < folders.size -> "Waiting for a scan"
        waiting > 0 -> ProblemCode.WAITING_FOR_DETAILS.filesLabel(waiting)
        pending > 0 -> if (pending == 1) "1 file is not ready" else "$pending files are not ready"
        total == 0 -> "No media files found"
        else -> "Library ready"
    }
    Div({ classes("as-library-readiness") }) {
        Div({ classes("as-library-readiness-heading") }) {
            Span({ classes("as-library-readiness-title") }) { Text(title) }
            Span { Text("$ready of $total files ready") }
        }
        if (total > 0) {
            Div({
                classes("as-library-readiness-bar")
                attr("aria-label", "$ready of $total files ready")
            }) {
                Div({
                    classes("ready")
                    attr("style", "width: ${ready * 100.0 / total}%")
                })
                Div({
                    classes("issues")
                    attr("style", "width: ${issues * 100.0 / total}%")
                })
            }
        }
        Div({ classes("as-library-readiness-caption") }) {
            Text("$checked of ${folders.size} folders checked")
            if (issues > 0) {
                Span({
                    attr("title", problems.entries.joinToString("\n") { (code, count) -> code.filesLabel(count) })
                }) { Text(" · $issues ${if (issues == 1) "needs" else "need"} attention") }
            }
            if (pending > 0) Text(" · $pending not ready")
        }
    }
}

@Composable
fun ActiveOperationDetail(op: OperationSummaryView) {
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

fun filesNeedAttention(count: Int): String = if (count == 1) "1 file needs attention" else "$count files need attention"

fun progressText(op: OperationSummaryView): String =
    when {
        !op.discoveryComplete -> "Checking folders…"
        op.state != OperationStateView.Running && op.backgroundTasks > 0 -> "Files processed · Updating artwork"
        op.state != OperationStateView.Running -> "Files processed"
        op.filesTotal > 0 -> "${op.filesProcessed} of ${op.filesTotal} files processed"
        else -> op.kind.label() + "…"
    }

private fun runProblem(
    code: anystream.models.ProblemCode?,
    message: String,
): String = code?.let { "${it.text().title}: $message" } ?: message
