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
package anystream.activity

import anystream.di.ServerScope
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.service.tasks.ServerTasks
import anystream.service.tasks.TaskRun
import anystream.service.tasks.scheduledTaskChanges
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Instant

/** Tells about the regular work of the server and its plugins, and what became of it. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<ActivitySource>(),
)
@Inject
class ServerTaskSource(
    private val serverTasks: ServerTasks,
    private val history: ActivityHistory,
    scope: CoroutineScope,
) : ActivitySource {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val tasks: Flow<List<ActivityTask>> = scheduledTaskChanges.map { findTasks() }

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val saved = mutableMapOf<String, Instant>()
            scheduledTaskChanges.collect {
                for (task in serverTasks.withOwnWork) {
                    val run = task.lastRun ?: continue
                    if (saved.put(task.id, run.startedAt) != run.startedAt) run.toEntry(task.name)?.let { save(it) }
                }
            }
        }
    }

    private fun findTasks(): List<ActivityTask> =
        serverTasks.withOwnWork.mapNotNull { task ->
            val startedAt = task.runningSince ?: return@mapNotNull null
            ActivityTask(
                id = "task:${task.id}",
                kind = ActivityKind.SERVER_TASK,
                state = ActivityState.RUNNING,
                name = task.name,
                startedAt = startedAt,
            )
        }

    private suspend fun save(entry: ActivityHistoryEntry) {
        try {
            history.add(entry)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Couldn't add '{}' to the history", entry.name, e)
        }
    }
}

/** Null when it isn't worth telling. */
internal fun TaskRun.toEntry(name: String): ActivityHistoryEntry? {
    val hasDoneSomething = report.isWorthTelling || report.done > 0 || report.removed > 0
    if (problem == null && !isRequested && !hasDoneSomething) return null
    return ActivityHistoryEntry(
        id = 0,
        kind = ActivityKind.SERVER_TASK,
        name = name,
        result = if (problem == null) ActivityResult.DONE else ActivityResult.FAILED,
        done = report.done,
        removed = report.removed,
        startedAt = startedAt,
        finishedAt = finishedAt,
    )
}
