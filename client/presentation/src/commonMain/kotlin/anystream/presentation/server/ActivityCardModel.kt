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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.attentionText
import anystream.client.util.detail
import anystream.client.util.mainTask
import anystream.client.util.shortTitle
import anystream.client.util.statusText
import anystream.client.util.summary
import anystream.client.util.text
import anystream.client.util.title
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ProblemGroupView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val SHOWN_TASKS = 3
private const val SHOWN_PROBLEMS = 2
private const val LOADED_GROUPS = 25

/** Several changes in a row only ask the server once more. */
internal val LOAD_INTERVAL = 3.seconds

/** What the web client and the apps say about the activity. */
object ActivityText {
    const val TITLE = "Activity"
    const val SHOW_ALL = "Show all"
    const val REVIEW = "Review"
    const val IDLE = "Up to date"
    const val IDLE_DETAIL = "Nothing to do right now"

    /** While something else needs attention. */
    const val NOTHING_RUNS = "Nothing is running"
    const val PAUSED = "Background work is paused"
    const val LAST = "Last finished"
}

/** What the server does, in short. */
data class ActivityCardModel(
    val snapshot: ActivitySnapshot,
    /** What is wrong with most of the files that need attention, null until it is loaded. */
    val attentionReason: String? = null,
    /** Null when there is none, or the user can't see it. */
    val last: ActivityHistoryEntry? = null,
    /** False where the files that need attention are shown next to it. */
    val showsAttention: Boolean = true,
    /** Whether anything on the page does, so that not all is well. */
    val needsAttention: Boolean = false,
) {
    /** Those that wait are below the others. */
    private val sorted = snapshot.tasks.sortedBy { it.state == ActivityState.WAITING }
    private val waiting = snapshot.tasks.count { it.state == ActivityState.WAITING }

    val tasks: List<ActivityTask> = sorted.take(SHOWN_TASKS)

    /** Like "2 more waiting", null when all are shown. */
    val moreLabel: String?
        get() {
            val hidden = sorted.drop(SHOWN_TASKS).ifEmpty { return null }
            return if (hidden.all { it.state == ActivityState.WAITING }) "${hidden.size} more waiting" else "${hidden.size} more"
        }

    /** Like "2 running · 2 waiting". With one task or none its row tells enough. */
    val summary: String?
        get() {
            val running = snapshot.tasks.count { it.state == ActivityState.RUNNING || it.state == null }
            if (running + waiting < 2) return null
            return listOfNotNull("$running running".takeIf { running > 0 }, "$waiting waiting".takeIf { waiting > 0 }).joinToString(" · ")
        }

    /** Null when nothing needs attention. */
    val attention: String? get() = snapshot.attentionCount.takeIf { it > 0 && showsAttention }?.let(::attentionText)

    /** Whether nothing else is worth a row. */
    val isQuiet: Boolean get() = tasks.isEmpty() && attention == null

    /** What it says when it [isQuiet]. */
    val quietTitle: String
        get() = when {
            snapshot.isPaused -> ActivityText.PAUSED
            needsAttention -> ActivityText.NOTHING_RUNS
            else -> ActivityText.IDLE
        }

    val quietDetail: String? get() = ActivityText.IDLE_DETAIL.takeIf { quietTitle == ActivityText.IDLE }

    /** What was done last, like "Scanned Movies · 12 added". */
    val lastLabel: String? get() = last?.let { listOfNotNull(it.title, it.detail()).joinToString(" · ") }

    /** For screen readers, without numbers that change all the time. */
    fun spokenText(
        task: ActivityTask,
        formatTime: (Instant) -> String,
    ): String {
        val status = if (task.state == ActivityState.RUNNING || task.state == null) "running" else task.statusText(formatTime)
        return listOfNotNull(task.title, status).joinToString()
    }

    /** Everything except the [tasks] at once for screen readers. */
    val spokenText: String
        get() = listOfNotNull(ActivityText.TITLE, attention, moreLabel, quietTitle.takeIf { isQuiet }).joinToString(". ")
}

/** Like "10 minutes ago". */
fun ActivityHistoryEntry.finishedAgo(now: Instant): String = finishedAt.toTimeAgo(now)

/** Null when it isn't finished. */
fun ActivityItem.finishedAgo(now: Instant): String? = finishedAt?.toTimeAgo(now)

/**
 * Null as long as the server doesn't tell what it does, which older ones never do.
 *
 * @param showsAttention see [ActivityCardModel.showsAttention].
 */
@Composable
fun activityCard(
    client: AnyStreamClient,
    showsAttention: Boolean = true,
): ActivityCardModel? {
    val current by client.activityStatus.snapshot.collectAsState()
    var shown by remember(client) { mutableStateOf(current) }
    LaunchedEffect(client, current) {
        // A new connection starts without one, for which nothing should disappear.
        if (current == null) delay(LOAD_INTERVAL)
        shown = current
    }
    val snapshot = current ?: shown ?: return null

    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    // The server refuses the history to everybody else.
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    var last by remember(client) { mutableStateOf<ActivityHistoryEntry?>(null) }
    LaunchedEffect(client, canConfigure, snapshot.historyAt) {
        if (canConfigure) {
            load {
                client.activity
                    .history()
                    .entries
                    .firstOrNull()
            }?.let { last = it }
        }
    }
    var reason by remember(client) { mutableStateOf<String?>(null) }
    LaunchedEffect(client, showsAttention, snapshot.attentionCount, snapshot.attentionAt) {
        if (!showsAttention) return@LaunchedEffect
        reason = if (snapshot.attentionCount == 0) {
            null
        } else {
            // The number changes with each file of a scan.
            delay(if (reason == null) 0.seconds else LOAD_INTERVAL)
            load { client.activity.problemGroups(limit = LOADED_GROUPS).groups }?.let(::attentionReason) ?: reason
        }
    }
    return remember(snapshot, reason, last, showsAttention) { ActivityCardModel(snapshot, reason, last, showsAttention) }
}

/** The card is complete without it, so it doesn't say when it fails. */
private suspend fun <T> load(request: suspend () -> T): T? =
    try {
        request()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

/** The names of the problems that most files have, like "Not matched". */
internal fun attentionReason(groups: List<ProblemGroupView>): String? {
    val counts = mutableMapOf<ProblemCode, Int>()
    groups.flatMap { it.problems.entries }.filter { it.key.needsAttention }.forEach { (code, files) ->
        counts[code] =
            (counts[code] ?: 0) + files
    }
    return counts.entries
        .sortedByDescending { it.value }
        .map { it.key.text().title }
        .distinct()
        .take(SHOWN_PROBLEMS)
        .joinToString(" · ")
        .ifEmpty { null }
}

/** What takes the place of the ring when nothing is running. */
enum class ActivityIcon { WAITING, DONE, ATTENTION }

/**
 * What the row in the menu says.
 *
 * @property icon null while something is running.
 * @property progress From 0 to 1, null while it isn't known.
 * @property problems Only while there are new ones.
 */
data class ActivityMenuText(
    val title: String,
    val detail: String? = null,
    val icon: ActivityIcon? = null,
    val progress: Float? = null,
    val problems: String? = null,
) {
    /** Without numbers that change all the time, as screen readers read each change while the row has the focus. */
    val label: String get() = listOfNotNull("Activity: $title", problems.takeIf { it != title }).joinToString()

    /** The second line, null when the [title] says it all. */
    val shownDetail: String? get() = problems?.takeIf { it != title } ?: detail
}

/** Null when nothing is going on. */
fun ActivitySnapshot.menuText(
    hasNewProblems: Boolean,
    formatTime: (Instant) -> String,
): ActivityMenuText? {
    val problems = if (hasNewProblems) attentionText(attentionCount) else null
    val main = mainTask() ?: return problems?.let { ActivityMenuText(it, icon = ActivityIcon.ATTENTION, problems = it) }
    // There is no room for the time that is left.
    val status = main.copy(secondsLeft = null).statusText(formatTime)
    val text = when (main.state) {
        ActivityState.DONE -> {
            ActivityMenuText(main.shortTitle, status, icon = ActivityIcon.DONE)
        }

        ActivityState.WAITING -> {
            val waiting = tasks.count { it.state == ActivityState.WAITING }
            ActivityMenuText(if (waiting == 1) main.shortTitle else "$waiting tasks waiting", status, icon = ActivityIcon.WAITING)
        }

        ActivityState.RUNNING, null -> {
            val progress = main.progress
            val isOnlyOne = tasks.count { it.state == ActivityState.RUNNING || it.state == null } == 1
            val percent = progress?.let { "${(it * 100).toInt()}%" }
            ActivityMenuText(
                title = if (isOnlyOne) main.shortTitle else summary() ?: main.shortTitle,
                detail = if (isOnlyOne) status else listOfNotNull(main.shortTitle, percent).joinToString(" · "),
                progress = progress,
            )
        }
    }
    return text.copy(problems = problems)
}
