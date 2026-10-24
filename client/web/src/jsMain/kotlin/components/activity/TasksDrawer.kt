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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.models.api.JobView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.TriggerView
import anystream.util.friendlyDuration
import kotlinx.browser.document
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/**
 * Diagnostic drawer that slides in from the right. Always scoped to a
 * single operation. Shows the per-stage worker task list with paging.
 *
 * Esc closes; clicking the backdrop closes; the drawer itself absorbs
 * its own clicks.
 */
@Composable
fun TasksDrawer(
    operation: OperationSummaryView,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    var currentOperation by remember(operation.rootJobId) { mutableStateOf(operation) }
    val pager = rememberActivityPager<JobView, Long>("tasks", operation.rootJobId, libraryId = operation.libraryId) { cursor ->
        if (cursor == null) currentOperation = client.activity.operationDetail(operation.rootJobId).summary
        val page = client.activity.operationTasks(operation.rootJobId, limit = 50, before = cursor)
        CursorPage(page.tasks, page.nextBefore)
    }
    val page by pager.state.collectAsState()
    val tasks = page.items
    DisposableEffect(operation.rootJobId, onClose) {
        val listener: (Event) -> Unit = { event ->
            if ((event as? KeyboardEvent)?.key == "Escape") {
                event.preventDefault()
                onClose()
            }
        }
        document.addEventListener("keydown", listener)
        onDispose { document.removeEventListener("keydown", listener) }
    }

    Div({
        classes("as-tasks-drawer-backdrop")
        onClick { onClose() }
    }) {
        Div({
            classes("as-tasks-drawer")
            attr("role", "dialog")
            attr("aria-modal", "true")
            attr("aria-label", "Operation tasks")
            onClick { it.stopPropagation() }
        }) {
            Div({ classes("as-tasks-drawer-header") }) {
                Div({ classes("as-tasks-drawer-header-text") }) {
                    Div({ classes("as-tasks-drawer-eyebrow") }) { Text("Tasks · diagnostic") }
                    Div({ classes("as-tasks-drawer-title") }) {
                        BiIcon(operation.kind.bootstrapIcon())
                        Span({ classes("as-tasks-drawer-title-label") }) { Text(operation.kind.label()) }
                        StatusPill(currentOperation.state)
                        if (operation.trigger == TriggerView.MANUAL) ManualBadge()
                    }
                    Div({ classes("as-tasks-drawer-target") }) {
                        Text("${operation.libraryName ?: operation.libraryId.value} · ${operation.targetPath}")
                    }
                }
                Button({
                    classes("as-iconbtn")
                    attr("title", "Close (Esc)")
                    onClick { onClose() }
                }) { BiIcon("bi-x") }
            }

            Div({ classes("as-tasks-drawer-body") }) {
                Div { Text("Tasks are temporary while work is running. Only the latest run summary and current file issues are kept.") }
                if (!currentOperation.diagnosticsAvailable) {
                    Div({ classes("as-tasks-drawer-empty") }) { Text("Work has finished. The result is saved in the latest run summary.") }
                }
                SectionTitle(
                    label = "Worker tasks",
                    trailing = {
                        Span({ classes("as-tasks-drawer-count") }) {
                            Text("${tasks.size} loaded")
                        }
                    },
                )
                when {
                    page.loading && tasks.isEmpty() -> Div { Text("Loading tasks…") }
                    page.failed && tasks.isEmpty() -> Unit
                    tasks.isEmpty() -> Div({ classes("as-tasks-drawer-empty") }) { Text("No active tasks.") }
                    else -> TaskTable(tasks)
                }
                PageControls(pager, page)
            }
        }
    }
}

@Composable
private fun TaskTable(tasks: List<JobView>) {
    Div({ classes("as-task-table") }) {
        Div({ classes("as-task-thead") }) {
            Div { Text("Stage") }
            Div { Text("Status") }
            Div { Text("Target") }
            Div { Text("Attempts") }
            Div { Text("Duration") }
        }
        tasks.forEachIndexed { i, task ->
            Div({
                classes("as-task-row")
                if (i < tasks.size - 1) classes("with-divider")
            }) {
                Div({ classes("as-task-stage") }) { Text(task.stage.name) }
                Div { JobStatusPill(task.state) }
                Div({ classes("as-task-target") }) {
                    Div { Text(task.targetId) }
                    task.lastError?.let { err ->
                        Div({ classes("as-task-error") }) { Text(err) }
                    }
                }
                Div { Text("${task.attemptCount} / ${task.maxAttempts}") }
                Div {
                    val durationSec = task.completedAt
                        ?.let { ((it - task.createdAt).coerceAtLeast(0)) / 1_000 }
                    Text(durationSec?.let(::friendlyDuration) ?: "—")
                }
            }
        }
    }
}

@Composable
private fun JobStatusPill(state: anystream.models.api.JobState) {
    val (label, tone) = when (state) {
        anystream.models.api.JobState.PENDING -> "Pending" to "pending"
        anystream.models.api.JobState.RUNNING -> "Running" to "running"
        anystream.models.api.JobState.DONE -> "Completed" to "completed"
        anystream.models.api.JobState.FAILED -> "Failed" to "failed"
        anystream.models.api.JobState.CANCELLED -> "Cancelled" to "cancelled"
    }
    Span({ classes("as-activity-pill", "tone-$tone") }) { Text(label) }
}
