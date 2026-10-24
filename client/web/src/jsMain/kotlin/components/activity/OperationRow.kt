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
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.TriggerView
import anystream.util.friendlyDuration
import anystream.util.relativeTimeAgo
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * One History audit row. Same layout shared by the global History tab and
 * the per-folder drill-in. Click anywhere to open the tasks drawer.
 */
@Composable
fun OperationRow(
    op: OperationSummaryView,
    showFolder: Boolean,
    divider: Boolean,
    onOpen: ((Long) -> Unit)?,
) {
    Div({
        classes("as-operation-row")
        if (showFolder) classes("with-folder")
        if (divider) classes("with-divider")
        if (onOpen != null) {
            classes("clickable")
            onClick { onOpen(op.rootJobId) }
        }
    }) {
        // Operation column
        Div({ classes("as-operation-col-label") }) {
            Div({ classes("as-operation-label-row") }) {
                BiIcon(op.kind.bootstrapIcon())
                Span({ classes("as-operation-label") }) { Text(op.kind.label()) }
                if (op.trigger == TriggerView.MANUAL) ManualBadge()
            }
            if (showFolder) {
                Div({ classes("as-operation-col-folder") }) {
                    Text("${op.libraryName ?: op.libraryId.value} · ${op.targetPath.substringAfterLast('/')}")
                }
            }
        }

        // Status column
        Div { StatusPill(op.state) }

        // Started · duration
        Div({ classes("as-operation-col-started") }) {
            Div { Text(relativeTimeAgo(op.startedAt)) }
            Div({ classes("as-operation-col-duration") }) {
                val text = if (op.state == OperationStateView.Running) {
                    "in progress"
                } else {
                    val durationSec = ((op.completedAt ?: op.startedAt) - op.startedAt).coerceAtLeast(0) / 1_000
                    "· ${friendlyDuration(durationSec)}"
                }
                Text(text)
            }
        }

        // Result column
        Div({ classes("as-operation-col-result") }) {
            Div({ classes("as-operation-result-row") }) {
                if (op.itemsAdded > 0) {
                    Span {
                        Span({ classes("tone-good") }) { Text("+${op.itemsAdded}") }
                        Text(" added")
                    }
                }
                if (op.itemsUpdated > 0) Span { Text("${op.itemsUpdated} updated") }
                if (op.itemsRemoved > 0) Span { Text("${op.itemsRemoved} removed") }
                if (op.state == OperationStateView.Running || op.backgroundTasks > 0) Span { Text(progressText(op)) }
                if (op.itemsFailed > 0) {
                    Span {
                        Span({ classes("tone-bad") }) { Text(op.itemsFailed.toString()) }
                        Text(" need attention")
                    }
                }
                if (op.itemsSkipped > 0) {
                    Span({ classes("tone-faint") }) { Text("${op.itemsSkipped} unchanged") }
                }
                if (op.itemsAdded == 0 && op.itemsFailed == 0 && op.itemsSkipped == 0 && op.itemsUpdated == 0 && op.itemsRemoved == 0 &&
                    op.lastError == null
                ) {
                    Span({ classes("tone-faint") }) { Text("—") }
                }
            }
            op.lastError?.let { err ->
                Div({ classes("as-operation-col-error") }) { Text(err) }
            }
        }

        // Actions
        Div({
            classes("as-operation-col-actions")
            onClick { it.stopPropagation() }
        }) {
            if (onOpen != null) {
                Button({
                    classes("as-iconbtn")
                    attr("title", "Inspect tasks")
                    onClick { onOpen(op.rootJobId) }
                }) { BiIcon("bi-chevron-right") }
            }
        }
    }
}

/**
 * Renders an [OperationRow] table with header and empty state.
 */
@Composable
fun OperationTable(
    operations: List<OperationSummaryView>,
    showFolder: Boolean = false,
    onOpen: ((Long) -> Unit)? = null,
    emptyText: String = "No operations yet.",
) {
    Div({ classes("as-operation-table") }) {
        Div({
            classes("as-operation-thead")
            if (showFolder) classes("with-folder")
        }) {
            Div { Text(if (showFolder) "Operation · folder" else "Operation") }
            Div { Text("Status") }
            Div { Text("Started · duration") }
            Div { Text("Result") }
            Div {}
        }
        Div({ classes("as-operation-tbody") }) {
            if (operations.isEmpty()) {
                Div({ classes("as-operation-empty") }) { Text(emptyText) }
            } else {
                operations.forEachIndexed { i, op ->
                    OperationRow(
                        op = op,
                        showFolder = showFolder,
                        divider = i < operations.size - 1,
                        onOpen = onOpen,
                    )
                }
            }
        }
    }
}
