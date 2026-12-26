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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.ACTIVITY_PAGE
import anystream.components.activity.BiIcon
import anystream.components.activity.Disclosure
import anystream.models.Permission
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.ServerTask
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsLink
import anystream.screens.settings.SettingsSection
import anystream.util.friendlyDuration
import anystream.util.relativeTimeAgo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val TASK_INTERVAL = 5.seconds

/** What administrators need to find problems and to survive them. */
@Composable
fun MaintenanceSection() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    SettingsSection("Maintenance") {
        SettingsGroup("Health") { HealthOverview(hasDetails = true) }
        if (Permission.Global in permissions.orEmpty()) {
            SettingsGroup(
                title = "Backups",
                hint = "Backups include users, settings, metadata and watch history, but not your media files or artwork. " +
                    "Copy them to another computer in case a disk fails, and keep them private because they contain password hashes.",
            ) { BackupList() }
        }
        SettingsGroup("Scheduled tasks") { TaskList() }
        SettingsGroup("More settings") {
            SettingsLink("All server settings", "/settings/system", "Every setting, including advanced ones")
        }
        SettingsGroup(
            title = "Log",
            hint = "The latest messages since the server started. The log includes file names but never passwords.",
        ) { ServerLog() }
    }
}

/** One line as long as everything works. [hasDetails] also offers all checks and to repeat them. */
@Composable
internal fun HealthOverview(hasDetails: Boolean) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val checks = rememberLoaded { client.admin.getHealth() }
    LoadingState(checks, "Couldn't load the server status.")
    val list = checks.value ?: return
    val problems = list.filter { it.status != HealthStatus.OK }
    if (problems.isEmpty()) {
        P({ classes("as-health-ok") }) {
            BiIcon("bi-check-circle-fill")
            Text("Everything is working")
        }
    } else {
        HealthRows("Problems", problems)
    }
    if (!hasDetails) return
    if (problems.size < list.size) Disclosure("Show all checks") { HealthRows("All checks", list) }
    SettingsButton(if (checks.isLoading) "Checking…" else "Check again", isEnabled = !checks.isLoading) {
        scope.launch { checks.load() }
    }
}

@Composable
private fun HealthRows(
    label: String,
    checks: List<HealthCheck>,
) {
    Ul({
        classes("list-unstyled", "mb-3")
        attr("aria-label", label)
    }) { checks.forEach { HealthRow(it) } }
}

@Composable
private fun HealthRow(check: HealthCheck) {
    val badge = when (check.status) {
        HealthStatus.OK -> null
        HealthStatus.WARNING -> "text-bg-warning" to "Warning"
        HealthStatus.ERROR -> "text-bg-danger" to "Problem"
        null -> "text-bg-secondary" to "Unknown"
    }
    SettingsRow(
        title = check.name,
        details = listOf(check.message),
        label = { badge?.let { (color, text) -> Span({ classes("badge", color, "ms-2") }) { Text(text) } } },
    )
}

@Composable
private fun TaskList() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val tasks = rememberLoaded(TASK_INTERVAL) { client.admin.getTasks() }
    LoadingState(tasks, "Couldn't load the scheduled tasks.")
    Ul({ classes("list-unstyled", "mb-3") }) {
        tasks.value.orEmpty().forEach { task ->
            key(task.id) {
                TaskRow(task) {
                    scope.launch {
                        try {
                            client.admin.startTask(task.id)
                            tasks.load()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            toaster.show("Couldn't start the task", ToastLevel.Error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskRow(
    task: ServerTask,
    onStart: () -> Unit,
) {
    val times = listOfNotNull(
        task.lastStartedAt?.let { start ->
            val duration = task.lastDuration?.takeIf { it >= 1.seconds }?.let { ", took ${friendlyDuration(it.inWholeSeconds)}" }
            "Last run ${relativeTimeAgo(start.toEpochMilliseconds())}${duration.orEmpty()}"
        },
        task.nextStartAt?.let { "next run ${it.toLocalText()}" },
    ).joinToString(" · ").replaceFirstChar(Char::uppercase)
    SettingsRow(
        title = task.name,
        details = listOfNotNull(task.description, task.detail, times.ifEmpty { null }),
        problem = task.problem?.let { "Last run failed: $it" },
        label = { if (task.isRunning) Span({ classes("badge", "text-bg-primary", "ms-2") }) { Text("Running") } },
    ) {
        if (task.isRunning) {
            CardLink(ACTIVITY_PAGE, {
                classes("as-btn-secondary", "flex-shrink-0")
                attr("aria-label", "Show progress: ${task.name}")
            }) { Text("Show progress") }
        } else if (task.canStart) {
            SettingsButton("Run now", "Run now: ${task.name}", onClick = onStart)
        }
    }
}

internal fun Instant.toLocalText(): String = Date(toEpochMilliseconds()).toLocaleString()
