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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.models.api.FolderView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.util.relativeTimeAgo
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

@Composable
fun FolderCard(
    folder: FolderView,
    onOpen: () -> Unit,
    onRescan: () -> Unit = {},
    onCancel: () -> Unit = {},
) {
    var hover by remember { mutableStateOf(false) }
    val activeOp = folder.activeOperation
    val active = activeOp != null && (activeOp.state == OperationStateView.Running || activeOp.backgroundTasks > 0)

    Div({
        classes("as-folder-card")
        if (active) classes("active")
        if (hover) classes("hover")
        onMouseEnter { hover = true }
        onMouseLeave { hover = false }
        onClick { onOpen() }
    }) {
        if (active) {
            Div({ classes("as-folder-card-rail") })
        }
        Div({
            classes("as-folder-card-icon")
        }) {
            BiIcon("bi-folder")
        }

        Div({ classes("as-folder-card-info") }) {
            Div({ classes("as-folder-card-title-line") }) {
                Span({ classes("as-folder-card-path") }) { Text(folder.path) }
            }
            Div({ classes("as-folder-card-stats") }) {
                Span { Text("${folder.readyCount.formatted()} ready") }
                if (folder.brokenCount > 0) {
                    Span {
                        Span({ classes("tone-broken") }) { Text(folder.brokenCount.toString()) }
                        Text(" broken")
                    }
                }
                if (folder.unmatchedCount > 0) {
                    Span {
                        Span({ classes("tone-unmatched") }) { Text(folder.unmatchedCount.toString()) }
                        Text(" unmatched")
                    }
                }
            }
        }

        Div({ classes("as-folder-card-right") }) {
            if (active) {
                ActiveOperationDetail(activeOp)
            } else {
                Div({ classes("as-folder-card-idle-time") }) {
                    val text = folder.lastScanCompletedAt
                        ?.let { "Last scan ${relativeTimeAgo(it)}" }
                        ?: "Never scanned"
                    Text(text)
                }
            }
        }

        Div({
            classes("as-folder-card-actions")
            onClick { it.stopPropagation() }
        }) {
            if (active) {
                IconBtn("bi-x", "Cancel") { onCancel() }
            } else {
                IconBtn("bi-arrow-clockwise", "Rescan", visibleOnHover = !hover) { onRescan() }
            }
            IconBtn("bi-chevron-right", "Open") { onOpen() }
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

@Composable
private fun IconBtn(
    icon: String,
    title: String,
    visibleOnHover: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-iconbtn", "size-sm")
        if (visibleOnHover) classes("on-hover")
        attr("title", title)
        onClick { onClick() }
    }) {
        BiIcon(icon)
    }
}

private fun Int.formatted(): String =
    this
        .toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()

fun progressText(op: OperationSummaryView): String =
    when {
        !op.discoveryComplete -> "Checking folders…"
        op.state != OperationStateView.Running && op.backgroundTasks > 0 -> "Files processed · Updating artwork"
        op.state != OperationStateView.Running -> "Files processed"
        op.filesTotal > 0 -> "${op.filesProcessed} of ${op.filesTotal} files processed"
        else -> op.kind.label() + "…"
    }
