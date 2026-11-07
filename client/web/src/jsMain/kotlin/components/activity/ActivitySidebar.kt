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
import anystream.models.Stage
import anystream.models.api.ActiveActivityView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationSummaryView
import anystream.util.relativeTimeAgo
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

@Composable
fun ActivitySidebarBlock(
    activity: ActiveActivityView,
    loading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    onOpen: () -> Unit,
    onOpenRun: (OperationSummaryView) -> Unit = {},
) {
    Div({ classes("as-activity-sidebar-section") }) {
        Div({ classes("as-activity-sidebar-header") }) {
            Span { Text("Activity") }
            Button({
                classes("as-activity-sidebar-view")
                onClick { onOpen() }
            }) {
                Text("View")
                BiIcon("bi-chevron-right")
            }
        }
        when {
            loading -> {
                Div({ classes("as-activity-sidebar-empty") }) { Text("Loading activity…") }
            }

            failed -> {
                Div({ classes("as-activity-sidebar-empty") }) {
                    Text("Activity unavailable")
                    Button({
                        classes("as-activity-sidebar-view")
                        onClick { onRetry() }
                    }) { Text("Retry") }
                }
            }

            activity.operations.isEmpty() && activity.previews.isEmpty() -> {
                Div({ classes("as-activity-sidebar-empty") }) {
                    Span({ classes("as-activity-sidebar-empty-dot") })
                    Text("Nothing running")
                }
            }

            else -> {
                Div({ classes("as-activity-sidebar-list") }) {
                    activity.operations.forEach { op -> ActivityScanLine(op) { onOpenRun(op) } }
                    activity.previews.forEach {
                        ActivityLine("Generating preview · ${it.libraryName}", it.fileName, it.startedAt, null)
                    }
                }
            }
        }
    }
}

@Composable
fun ActivityScanLine(
    op: OperationSummaryView,
    onOpen: (() -> Unit)? = null,
) {
    val progress = if (op.discoveryComplete && op.filesTotal > 0 && op.filesProcessed < op.filesTotal) {
        (op.filesProcessed.toDouble() / op.filesTotal * 100).coerceIn(0.0, 100.0)
    } else {
        null
    }
    val stages = op.perStageProgress.filterValues { it.running > 0 }.keys.joinToString(" · ") {
        when (it) {
            Stage.DISCOVER -> "Checking folders"
            Stage.IDENTIFY -> "Matching files"
            Stage.ANALYZE -> "Analyzing files"
            Stage.ENRICH -> "Updating library"
            Stage.REFRESH_METADATA -> "Refreshing metadata"
            Stage.FETCH_IMAGE -> "Updating artwork"
        }
    }
    val status = when {
        op.runningCount == 0 -> "Queued"
        progress != null -> "${op.filesProcessed} of ${op.filesTotal} files · ${stages.ifEmpty { "Processing" }}"
        stages.isNotEmpty() -> stages
        op.kind == OperationKindView.SCAN && !op.discoveryComplete -> "Checking folders"
        else -> "Processing"
    }
    val problems = if (op.itemsFailed > 0) " · ${op.itemsFailed} with problems" else ""
    ActivityLine("${op.kind.label()} · ${op.libraryName ?: op.libraryId.value}", status + problems, op.startedAt, progress, onOpen)
}

@Composable
private fun ActivityLine(
    title: String,
    status: String,
    startedAt: Long,
    progress: Double?,
    onOpen: (() -> Unit)? = null,
) {
    Div({
        classes("as-activity-sidebar-line")
        attr("title", "$status · Started ${relativeTimeAgo(startedAt)}")
        if (onOpen != null) {
            classes("clickable")
            attr("role", "button")
            attr("tabindex", "0")
            onClick { onOpen() }
            onKeyDown { if (it.key == "Enter") onOpen() }
        }
    }) {
        Div({ classes("as-activity-sidebar-line-row") }) {
            Span({ classes("as-activity-sidebar-spinner") }) { BiIcon("bi-arrow-repeat") }
            Div({ classes("as-activity-sidebar-line-text") }) {
                Div({ classes("as-activity-sidebar-line-title") }) { Text(title) }
                Div({ classes("as-activity-sidebar-line-status") }) { Text(status) }
            }
        }
        if (progress != null) {
            Div({ classes("as-activity-progress-thin") }) {
                Div({ attr("style", "width: ${progress.toInt()}%;") })
            }
        } else {
            Div({ classes("as-activity-progress-shimmer") }) { Div { } }
        }
    }
}
