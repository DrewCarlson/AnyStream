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
import anystream.client.util.label
import anystream.client.util.text
import anystream.components.media.count
import anystream.models.RunCause
import anystream.models.api.JobView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.util.friendlyDuration
import anystream.util.relativeTimeAgo
import kotlinx.browser.document
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/**
 * One run, from the right edge: what started it, how far it got, what it
 * changed and what went wrong, with its raw tasks as diagnostics while it runs.
 *
 * Esc closes; clicking the backdrop closes; the drawer itself absorbs
 * its own clicks.
 */
@Composable
fun RunDrawer(
    operation: OperationSummaryView,
    onClose: () -> Unit,
    onOpenProblems: (OperationSummaryView) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val runPager = rememberActivityPager<OperationSummaryView, Unit>("run", operation.rootJobId, libraryId = operation.libraryId) {
        CursorPage(listOf(client.activity.operationDetail(operation.rootJobId).summary), null)
    }
    val currentOperation = runPager.state
        .collectAsState()
        .value.items
        .firstOrNull() ?: operation
    val pager = rememberActivityPager<JobView, Long>("tasks", operation.rootJobId, libraryId = operation.libraryId) { cursor ->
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
            attr("aria-label", "Run details")
            onClick { it.stopPropagation() }
        }) {
            Div({ classes("as-tasks-drawer-header") }) {
                Div({ classes("as-tasks-drawer-header-text") }) {
                    Div({ classes("as-tasks-drawer-eyebrow") }) { Text("Run · ${currentOperation.cause.label()}") }
                    Div({ classes("as-tasks-drawer-title") }) {
                        BiIcon(operation.kind.bootstrapIcon())
                        Span({ classes("as-tasks-drawer-title-label") }) { Text(operation.kind.label()) }
                        StatusPill(currentOperation.state)
                        if (currentOperation.cause == RunCause.USER) ManualBadge()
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
                RunSummary(currentOperation)
                if (currentOperation.itemsFailed > 0 || currentOperation.lastError != null) {
                    SectionTitle("Problems")
                    currentOperation.lastError?.let { error ->
                        val title = currentOperation.lastProblemCode?.text()?.title
                        Div({ classes("as-folder-status-error") }) { Text(listOfNotNull(title, error).joinToString(": ")) }
                    }
                    if (currentOperation.itemsFailed > 0) {
                        Button({
                            classes("as-btn-secondary")
                            onClick { onOpenProblems(currentOperation) }
                        }) {
                            val count = currentOperation.itemsFailed
                            Text("Review ${if (count == 1) "1 file" else "$count files"} with problems")
                        }
                    }
                }
                if (currentOperation.diagnosticsAvailable) {
                    Disclosure("Diagnostics") {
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
    }
}

@Composable
private fun RunSummary(run: OperationSummaryView) {
    val end = run.completedAt ?: kotlin.js.Date
        .now()
        .toLong()
    val outcomes = buildList {
        if (run.filesTotal > 0) add("${run.filesProcessed} of ${run.filesTotal} files")
        if (run.itemsAdded > 0) add("${run.itemsAdded} added")
        if (run.itemsUpdated > 0) add("${run.itemsUpdated} updated")
        if (run.itemsRemoved > 0) add("${run.itemsRemoved} removed")
        if (run.itemsSkipped > 0) add("${run.itemsSkipped} unchanged")
        if (run.itemsFailed > 0) add("${run.itemsFailed} with problems")
        if (run.backgroundTasks > 0) add(count(run.backgroundTasks, "artwork download") + " left")
    }
    Div({ classes("as-run-summary") }) {
        Span { Text("Started ${relativeTimeAgo(run.startedAt)}") }
        Span { Text(friendlyDuration(((end - run.startedAt) / 1_000).coerceAtLeast(0))) }
        outcomes.forEach { Span { Text(it) } }
    }
    if (run.diagnosticsAvailable && run.perStageProgress.isNotEmpty()) {
        Div({ classes("as-run-stages") }) {
            run.perStageProgress.forEach { (stage, progress) ->
                Div({ classes("as-run-stage") }) {
                    Span { Text(stageLabel(stage)) }
                    Span {
                        Text(
                            "${progress.done} of ${progress.total}" + if (progress.running >
                                0
                            ) {
                                " · ${progress.running} running"
                            } else {
                                ""
                            },
                        )
                    }
                }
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
                Div({ classes("as-task-stage") }) { Text(stageLabel(task.stage)) }
                Div { JobStatusPill(task.state) }
                Div({ classes("as-task-target") }) {
                    Div({ title(task.targetId) }) { Text(task.targetLabel ?: task.targetId) }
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
