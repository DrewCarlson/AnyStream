/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.ServerTask
import anystream.presentation.core.LastLoaded
import anystream.presentation.history.toDayLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val PROGRESS_INTERVAL = 3.seconds

/** They also start by themselves. */
private val SCHEDULE_INTERVAL = 30.seconds

/** The setting that decides when or whether a task runs. */
private val TASK_SETTINGS = mapOf(
    "backup" to "backups.interval",
    "libraries" to "libraries.scan_interval",
    "metadata" to "refresh.released_recent_cadence",
    "subtitles" to "subtitles.auto_languages",
    "markers" to "markers.enabled",
    "previews" to "previews.enabled",
    "loudness" to "loudness.enabled",
)

/** The interval of the others says how old something may be, not how often they run. */
private val TASKS_WITH_INTERVAL = setOf("backup", "libraries")

/** What the server does regularly, at the end of the activity. */
data class SchedulesModel(
    /** Null until they are loaded. */
    val rows: List<ScheduleRow>? = null,
    val hasFailed: Boolean = false,
    /** Of what was started here. */
    val feedback: ServerFeedback = ServerFeedback(),
    val onRetry: () -> Unit = {},
) {
    companion object {
        const val TITLE = "Scheduled tasks"
        const val RUN = "Run now"
        const val FAILED = "Couldn't load the scheduled tasks."
    }
}

data class ScheduleRow(
    val id: String,
    val title: String,
    /** What it does, where there is room for it. */
    val help: String,
    /** Like "Every day", "Runs after a scan" or "Off". */
    val schedule: String? = null,
    /** Since the server was started. */
    val lastStartedAt: Instant? = null,
    val isRunning: Boolean = false,
    /** What it does at the moment. */
    val detail: String? = null,
    val problem: String? = null,
    /** Like "Change schedule", null when there is nothing to change. */
    val link: SettingLink? = null,
    /** Null while it is running, and for what can't be started. */
    val onStart: (() -> Unit)? = null,
) {
    /** Like "Every day · Last run today, 03:00". [formatTime] shows the time of day. */
    fun text(
        now: Instant,
        zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
        formatTime: (Instant) -> String,
    ): String {
        if (isRunning) return listOfNotNull("Running", detail).joinToString(" · ")
        val last = lastStartedAt?.let { start ->
            val day = when (val label = start.toDayLabel(now, zone)) {
                "Today", "Yesterday" -> label.lowercase()
                else -> label
            }
            "Last run $day, ${formatTime(start)}"
        }
        return listOfNotNull(schedule, last).joinToString(" · ").ifEmpty { "Not run since the server started" }
    }
}

/** Null when the server refuses it. Only for those who configure the server. */
@Composable
fun schedules(client: AnyStreamClient): SchedulesModel? {
    val scope = rememberCoroutineScope()
    return schedules(client, remember(client) { LastLoaded() }, remember { ServerActions(scope) })
}

@Composable
internal fun schedules(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
    actions: ServerActions,
): SchedulesModel? {
    val scope = rememberCoroutineScope()
    val content = lastLoaded.rememberServerContent(client.admin::getTasks)
    val settings = rememberLinkedSettings(client)
    var starting by remember { mutableStateOf<String?>(null) }
    val isAnyRunning = content.value.orEmpty().any { it.isRunning }
    LaunchedEffect(content, isAnyRunning) {
        while (!content.isForbidden) {
            content.load()
            delay(if (isAnyRunning) PROGRESS_INTERVAL else SCHEDULE_INTERVAL)
        }
    }
    if (content.isForbidden) return null

    fun start(task: ServerTask) =
        actions.run("Couldn't start the task. Try again.") {
            starting = task.id
            try {
                client.admin.startTask(task.id)
                content.load()
            } finally {
                starting = null
            }
            null
        }

    return SchedulesModel(
        rows = content.value?.map { task ->
            val row = task.toRow(settings)
            row.copy(
                isRunning = row.isRunning || starting == task.id,
                onStart = if (task.canStart && !task.isRunning && starting != task.id) ({ start(task) }) else null,
            )
        },
        hasFailed = content.hasFailed,
        feedback = actions.feedback,
        onRetry = { scope.launch { content.load() } },
    )
}

/** Without a way to start it. */
internal fun ServerTask.toRow(settings: LinkedSettings): ScheduleRow {
    val setting = TASK_SETTINGS[id]?.let(settings::find)
    return ScheduleRow(
        id = id,
        title = name,
        help = description,
        schedule = when {
            setting?.isOff == true -> "Off"
            !canStart -> "Runs after a scan"
            id in TASKS_WITH_INTERVAL -> setting?.text
            else -> null
        },
        lastStartedAt = lastStartedAt,
        isRunning = isRunning,
        detail = detail,
        problem = problem?.let { "Last run failed: $it" },
        link = setting?.run { link(if (isInterval) "Change schedule" else "Change setting") },
    )
}
