package anystream.components.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.models.api.JobView
import anystream.models.api.OperationSummaryView
import anystream.models.api.OperationStateView
import anystream.models.api.TriggerView
import anystream.util.friendlyDuration
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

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
    var tasks by remember { mutableStateOf<List<JobView>>(emptyList()) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(operation.rootJobId) {
        runCatching { client.activity.operationTasks(operation.rootJobId, limit = 50) }
            .onSuccess { tasks = it.tasks }
            .onFailure { loadFailed = true }
    }

    Div({
        classes("as-tasks-drawer-backdrop")
        onClick { onClose() }
    }) {
        Div({
            classes("as-tasks-drawer")
            onClick { it.stopPropagation() }
        }) {
            Div({ classes("as-tasks-drawer-header") }) {
                Div({ classes("as-tasks-drawer-header-text") }) {
                    Div({ classes("as-tasks-drawer-eyebrow") }) { Text("Tasks · diagnostic") }
                    Div({ classes("as-tasks-drawer-title") }) {
                        BiIcon(operation.kind.bootstrapIcon())
                        Span({ classes("as-tasks-drawer-title-label") }) { Text(operation.kind.label()) }
                        StatusPill(operation.state)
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
                SectionTitle(
                    label = "Worker tasks",
                    trailing = {
                        Span({ classes("as-tasks-drawer-count") }) {
                            Text("${tasks.size} loaded · max 50")
                        }
                    },
                )
                when {
                    loadFailed -> Div({ classes("as-tasks-drawer-empty") }) { Text("Failed to load tasks.") }
                    tasks.isEmpty() -> Div({ classes("as-tasks-drawer-empty") }) { Text("No tasks recorded.") }
                    else -> TaskTable(tasks)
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
