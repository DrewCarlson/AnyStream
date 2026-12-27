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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.statusText
import anystream.client.util.title
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.random.Random
import kotlin.time.Instant

internal val ActivityKind?.icon: String
    get() = when (this) {
        ActivityKind.SCAN -> "bi-search"
        ActivityKind.DOWNLOAD -> "bi-download"
        ActivityKind.IMPORT -> "bi-folder-plus"
        ActivityKind.METADATA -> "bi-arrow-repeat"
        ActivityKind.PREVIEWS -> "bi-images"
        ActivityKind.MARKERS -> "bi-skip-forward"
        ActivityKind.LOUDNESS -> "bi-soundwave"
        ActivityKind.OPTIMIZE -> "bi-lightning-charge"
        ActivityKind.SERVER_TASK, null -> "bi-gear"
    }

@Composable
internal fun ActivityTaskList(
    tasks: List<ActivityTask>,
    label: String,
) {
    Ul({
        classes("list-unstyled", "as-activity-tasks")
        attr("aria-label", label)
    }) { tasks.forEach { task -> key(task.id) { ActivityTaskRow(task) } } }
}

/** Keeps its height when the numbers change. Shows the current files when it is pressed. */
@Composable
private fun ActivityTaskRow(task: ActivityTask) {
    val statusId = remember { "activity-status-${Random.nextInt(Int.MAX_VALUE)}" }
    var isOpen by remember { mutableStateOf(false) }
    // Between two files there can be fewer or none, for which nothing should move.
    var mostFiles by remember { mutableIntStateOf(task.current.size) }
    LaunchedEffect(task.current.size) { mostFiles = maxOf(mostFiles, task.current.size) }

    Li({
        classes("as-activity-task")
        if (task.state == ActivityState.WAITING) classes("is-waiting")
        if (task.state == ActivityState.DONE) classes("is-done")
    }) {
        Div({ classes("as-activity-task-row") }) {
            if (mostFiles > 0) {
                Button({
                    classes("as-activity-task-main")
                    type(ButtonType.Button)
                    // Otherwise each new number would be a new name of the button, which is read out.
                    attr("aria-label", task.title)
                    attr("aria-describedby", statusId)
                    attr("aria-expanded", isOpen.toString())
                    onClick { isOpen = !isOpen }
                }) {
                    TaskText(task, statusId)
                    BiIcon("bi-chevron-right", listOf("as-activity-chevron"))
                }
            } else {
                Div({ classes("as-activity-task-main") }) { TaskText(task, statusId) }
            }
            TaskActions(task)
        }
        if (isOpen && mostFiles > 0) {
            Ul({
                classes("list-unstyled", "as-activity-files")
                attr("aria-label", "Files in progress")
                style { property("--as-files", "$mostFiles") }
            }) { task.current.forEach { file -> Li { Text(file) } } }
        }
    }
}

@Composable
private fun TaskText(
    task: ActivityTask,
    statusId: String,
) {
    val isWaiting = task.state == ActivityState.WAITING
    val isDone = task.state == ActivityState.DONE
    BiIcon(if (isDone) "bi-check2-circle" else task.kind.icon)
    Div({ classes("as-activity-item-text") }) {
        Div { Text(task.title) }
        Div({
            id(statusId)
            classes("as-activity-item-detail")
        }) { Text(task.statusText(Instant::toPlannedTime) ?: "Running") }
        val progress = if (isDone) 1f else task.progress
        if (progress != null || !isWaiting) {
            Div({
                classes("as-activity-bar")
                if (progress == null) classes("is-indeterminate")
                // The text says the same.
                attr("aria-hidden", "true")
            }) { Div({ if (progress != null) style { property("transform", "scaleX($progress)") } }) }
        }
    }
}

@Composable
private fun TaskActions(task: ActivityTask) {
    val client = LocalAnyStreamClient.current
    val requests = rememberActivityRequests()
    val canRetry = task.canRetry && task.state == ActivityState.WAITING
    val canCancel = task.canCancel && task.state != ActivityState.DONE
    if (!canRetry && !canCancel) return
    Div({ classes("as-activity-actions") }) {
        if (canRetry) {
            TaskButton("Try now", task, requests.isBusy) {
                requests.run("Couldn't try again") { client.activity.retryTask(task.id) }
            }
        }
        if (canCancel) {
            TaskButton("Cancel", task, requests.isBusy) {
                requests.run("Couldn't cancel the task") { client.activity.cancelTask(task.id) }
            }
        }
    }
}

@Composable
private fun TaskButton(
    text: String,
    task: ActivityTask,
    isBusy: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-secondary")
        type(ButtonType.Button)
        attr("aria-label", "$text: ${task.title}")
        if (isBusy) disabled()
        onClick { onClick() }
    }) { Text(text) }
}
