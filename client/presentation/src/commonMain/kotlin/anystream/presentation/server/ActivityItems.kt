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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.currentText
import anystream.client.util.title
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val UPDATE_INTERVAL = 3.seconds

/** The files or titles that some work is about. */
data class ActivityItemsModel(
    /** Null until they are loaded, empty when nothing is known about them. */
    val groups: List<ActivityItemGroup>? = null,
    /** Whether more were finished than are listed. */
    val isShortened: Boolean = false,
    val hasFailed: Boolean = false,
    val onRetry: () -> Unit = {},
) {
    companion object {
        const val NONE = "No details yet"
        const val SHORTENED = "Only the latest are listed."
    }
}

data class ActivityItemGroup(
    val title: String,
    val items: List<ActivityItem>,
    val state: ActivityItemState? = null,
    /** For how many there should be room, as there can be fewer for a moment. */
    val rows: Int = items.size,
)

/** Loads them again and again as long as they are shown. */
@Composable
fun activityItems(
    client: AnyStreamClient,
    task: ActivityTask,
): ActivityItemsModel {
    val scope = rememberCoroutineScope()
    var isUnknown by remember(task.id) { mutableStateOf(false) }
    val content = remember(task.id) {
        ServerContent {
            try {
                client.activity.taskItems(task.id)
            } catch (e: Throwable) {
                isUnknown = e.isUnknownRequest
                throw e
            }
        }
    }
    LaunchedEffect(content) {
        while (true) {
            content.load()
            delay(UPDATE_INTERVAL)
        }
    }
    // An older server only knows the present ones, and a task can have just ended.
    val items = content.value ?: task.presentItems().takeIf { it.isNotEmpty() || isUnknown }
    val isRunning = task.state == ActivityState.RUNNING
    var mostRunning by remember(task.id) { mutableIntStateOf(0) }
    val running = items.orEmpty().count { it.state == ActivityItemState.RUNNING }
    LaunchedEffect(running) { mostRunning = maxOf(mostRunning, running) }
    return ActivityItemsModel(
        groups = items?.toGroups(runningRows = if (isRunning) maxOf(mostRunning, running) else 0),
        isShortened = content.value?.isShortened(task.done) == true,
        hasFailed = items == null && content.hasFailed,
        onRetry = { scope.launch { content.load() } },
    )
}

@Composable
fun activityItems(
    client: AnyStreamClient,
    entry: ActivityHistoryEntry,
): ActivityItemsModel {
    val scope = rememberCoroutineScope()
    val content = remember(entry.id) { ServerContent { client.activity.historyItems(entry.id) } }
    LaunchedEffect(content) { content.load() }
    val items = content.value
    return ActivityItemsModel(
        groups = items?.toGroups(),
        isShortened = items?.isShortened(entry.done) == true,
        hasFailed = content.hasFailed,
        onRetry = { scope.launch { content.load() } },
    )
}

/** What the [task] works on. The last one stays between two of them, for which nothing should move. */
@Composable
fun rememberCurrentText(task: ActivityTask): String? {
    var last by remember(task.id) { mutableStateOf(task.currentText) }
    LaunchedEffect(task.id, task.currentText) { task.currentText?.let { last = it } }
    return (task.currentText ?: last).takeIf { task.state == ActivityState.RUNNING || task.state == null }
}

private fun ActivityTask.presentItems(): List<ActivityItem> =
    currentItems.ifEmpty { current.map { ActivityItem(it, state = ActivityItemState.RUNNING) } }

private fun List<ActivityItem>.isShortened(done: Int): Boolean = isNotEmpty() && count { it.finishedAt != null } < done

/** Those with a state that isn't known are left out, only newer servers have others. */
internal fun List<ActivityItem>.toGroups(runningRows: Int = 0): List<ActivityItemGroup> =
    ActivityItemState.entries.mapNotNull { state ->
        val items = filter { it.state == state }
        val rows = if (state == ActivityItemState.RUNNING) maxOf(runningRows, items.size) else items.size
        if (rows == 0) null else ActivityItemGroup(state.title, items, state, rows)
    }
