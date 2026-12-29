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

import anystream.db.MAX_ACTIVITY_ITEMS
import anystream.db.WorkTarget
import anystream.db.WorkTargetInfo
import anystream.jobs.fileNameOf
import anystream.library.jobs.EndedJob
import anystream.library.jobs.JobState
import anystream.library.jobs.TargetKind
import anystream.models.DirectoryId
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.Stage
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import kotlin.time.Instant

/** Stages after which something can be said about a file. */
private val FILE_STAGES = setOf(Stage.IDENTIFY, Stage.ANALYZE, Stage.ENRICH)

internal fun WorkTargetInfo.toItem(
    state: ActivityItemState,
    problem: ProblemCode? = null,
    message: String? = null,
    finishedAt: Instant? = null,
): ActivityItem {
    val fileName = path?.let(::fileNameOf)
    // Without a title it is the path, which is long.
    val name = if (title == path) fileName.orEmpty() else title
    return ActivityItem(
        title = name,
        detail = detail,
        fileName = fileName?.takeIf { it != name },
        mediaKind = mediaKind,
        libraryName = libraryName,
        state = state,
        problem = problem,
        message = message,
        finishedAt = finishedAt,
    )
}

/** Null for a whole library, which the task names already. */
internal fun workTargetOf(
    kind: TargetKind,
    id: String,
): WorkTarget? =
    when (kind) {
        TargetKind.MEDIA_LINK -> WorkTarget.File(MediaLinkId(id))
        TargetKind.METADATA -> WorkTarget.Title(id)
        TargetKind.DIRECTORY -> WorkTarget.Folder(DirectoryId(id))
        else -> null
    }

internal val EndedJob.itemState: ActivityItemState
    get() = when {
        problem?.code == ProblemCode.WAITING_FOR_DETAILS -> ActivityItemState.WAITING
        state == JobState.FAILED || problem?.code?.run { blocking && needsAttention } == true -> ActivityItemState.FAILED
        else -> ActivityItemState.DONE
    }

/** Whether it is worth telling, unlike pictures and what was cancelled. */
internal fun EndedJob.isItem(isScan: Boolean): Boolean =
    when {
        state == JobState.CANCELLED -> false

        targetKind == TargetKind.MEDIA_LINK -> stage in FILE_STAGES

        // Scans tell about the files of a title.
        targetKind == TargetKind.METADATA -> stage == Stage.REFRESH_METADATA && (!isScan || itemState == ActivityItemState.FAILED)

        else -> false
    }

/** The last things that the present tasks have finished. */
internal class ActivityItemLog {
    private class Entry(
        val stage: Stage,
        val item: ActivityItem,
    )

    private val tasks = mutableMapOf<String, LinkedHashMap<WorkTarget, Entry>>()

    fun add(
        taskId: String,
        target: WorkTarget,
        stage: Stage,
        item: ActivityItem,
    ) {
        val entries = tasks.getOrPut(taskId) { LinkedHashMap() }
        val present = entries[target]
        // Another stage doesn't solve it.
        if (present?.item?.state == ActivityItemState.FAILED && present.stage != stage && item.state != ActivityItemState.FAILED) return
        entries -= target
        entries[target] = Entry(stage, item)
        if (entries.size > MAX_ACTIVITY_ITEMS) {
            val oldest = entries.entries.find { it.value.item.state != ActivityItemState.FAILED } ?: entries.entries.first()
            entries -= oldest.key
        }
    }

    /** The newest first. */
    fun find(taskId: String): List<ActivityItem> =
        tasks[taskId]
            ?.values
            .orEmpty()
            .reversed()
            .map { it.item }

    /** In the order in which they were finished. */
    fun take(taskId: String): List<ActivityItem> =
        tasks
            .remove(taskId)
            ?.values
            .orEmpty()
            .map { it.item }
}

/** Keeps the order of those with the same state. */
internal fun List<ActivityItem>.inOrder(): List<ActivityItem> = sortedBy { it.state?.ordinal ?: Int.MAX_VALUE }
