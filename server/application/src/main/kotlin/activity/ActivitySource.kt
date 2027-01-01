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

import anystream.models.api.ActivityItem
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityTask
import kotlinx.coroutines.flow.Flow

/** Tells about one or several kinds of work. */
interface ActivitySource {
    /** What has to be done right now, also while it waits. Empty when nothing is left. [ActivityCenter] keeps it steady. */
    val tasks: Flow<List<ActivityTask>>

    /** Whether a task that has just left [tasks] ended without its work being done, for example as it failed or was paused. */
    fun hasStopped(taskId: String): Boolean = false

    /** The files or titles of a task: all that it works on, and the last ones that are finished. Null when there is no such task. */
    suspend fun findItems(taskId: String): List<ActivityItem>? = null

    /** Returns null when there is no such task, or it can't be cancelled. */
    suspend fun cancel(taskId: String): CancelResult? = null

    /** Tries a waiting task right away. Returns false when there is no such task. */
    suspend fun retry(taskId: String): Boolean = false
}

enum class CancelResult {
    ALL,

    /** The task goes on with other work, which can't be cancelled or is new. */
    PART,
}

/** What was done since the server was started, for the history. The numbers only ever increase. */
data class WorkTotals(
    val kind: ActivityKind,
    val done: Int = 0,
    val failed: Int = 0,
)
