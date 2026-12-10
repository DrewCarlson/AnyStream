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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.LinkedText
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.Permission
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.ServerTask
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsSubheading
import anystream.util.friendlyDuration
import anystream.util.relativeTimeAgo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import kotlin.js.Date
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val TASK_INTERVAL = 5.seconds

/** What administrators need to find problems and to survive them. */
@Composable
fun AdvancedSection() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val isAdministrator = Permission.Global in permissions.orEmpty()
    SettingsSection(
        title = "Advanced",
        subtitle = "The state of the server, its backups, its regular work, who is told about it, its plugins, and its log.",
    ) {
        if (!isAdministrator && Permission.ConfigureSystem !in permissions.orEmpty()) {
            P { Text("You need the permission to configure the server.") }
            return@SettingsSection
        }
        SettingsSubheading("Health")
        HealthList()
        if (isAdministrator) {
            SettingsSubheading("Backups")
            BackupList()
        }
        SettingsSubheading("Regular work")
        TaskList()
        SettingsSubheading("System settings")
        P { LinkedText("/admin/settings") { Text("Change how the server works, and the keys of other services") } }
        SettingsSubheading("Webhooks")
        WebhookList()
        if (isAdministrator) {
            SettingsSubheading("Plugins")
            PluginList()
        }
        SettingsSubheading("Log")
        ServerLog()
    }
}

/** Something from the server that can be loaded again, and stays when that fails. */
internal class Loaded<T>(
    private val load: suspend () -> T,
) {
    var value by mutableStateOf<T?>(null)
        private set
    var hasFailed by mutableStateOf(false)
        private set
    var isLoading by mutableStateOf(false)
        private set

    suspend fun load() {
        isLoading = true
        try {
            value = load.invoke()
            hasFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            hasFailed = true
        } finally {
            isLoading = false
        }
    }
}

/** Loads at once, and again after each [interval]. */
@Composable
internal fun <T> rememberLoaded(
    interval: Duration = Duration.INFINITE,
    load: suspend () -> T,
): Loaded<T> {
    val loaded = remember { Loaded(load) }
    LaunchedEffect(loaded) {
        while (true) {
            loaded.load()
            delay(interval)
        }
    }
    return loaded
}

@Composable
internal fun LoadingState(
    loaded: Loaded<*>,
    failure: String,
) {
    if (loaded.hasFailed) {
        FormMessage(failure, isError = true)
    } else if (loaded.value == null) {
        P { Text("Loading…") }
    }
}

/** A row of a list with its actions at the end, which move below the text on phones. */
@Composable
internal fun SettingsRow(
    title: String,
    details: List<String>,
    problem: String? = null,
    label: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
) {
    Li({
        classes("d-flex", "flex-wrap", "align-items-center", "border-bottom", "py-3")
        style { gap(10.px) }
    }) {
        Div({
            classes("flex-grow-1")
            style {
                property("flex-basis", "260px")
                property("overflow-wrap", "anywhere")
            }
        }) {
            Div {
                Text(title)
                label()
            }
            details.forEach { Div({ classes("text-secondary", "small") }) { Text(it) } }
            if (problem != null) Div({ classes("text-danger", "small") }) { Text(problem) }
        }
        actions()
    }
}

@Composable
private fun HealthList() {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val checks = rememberLoaded { client.admin.getHealth() }
    LoadingState(checks, "The state of the server could not be loaded.")
    checks.value?.let { list ->
        Ul({
            classes("list-unstyled", "mb-3")
            attr("aria-label", "Health")
        }) { list.forEach { HealthRow(it) } }
    }
    SettingsButton(if (checks.isLoading) "Checking…" else "Check again", isEnabled = !checks.isLoading) {
        scope.launch { checks.load() }
    }
}

@Composable
private fun HealthRow(check: HealthCheck) {
    val (color, label) = when (check.status) {
        HealthStatus.OK -> "text-bg-success" to "OK"
        HealthStatus.WARNING -> "text-bg-warning" to "Warning"
        HealthStatus.ERROR -> "text-bg-danger" to "Problem"
        null -> "text-bg-secondary" to "Unknown"
    }
    SettingsRow(check.name, listOf(check.message), label = { Span({ classes("badge", color, "ms-2") }) { Text(label) } })
}

@Composable
private fun TaskList() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val tasks = rememberLoaded(TASK_INTERVAL) { client.admin.getTasks() }
    LoadingState(tasks, "The tasks could not be loaded.")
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
                            toaster.show("The task could not be started", ToastLevel.Error)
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
        problem = task.problem?.let { "Failed the last time: $it" },
        label = { if (task.isRunning) Span({ classes("badge", "text-bg-primary", "ms-2") }) { Text("Running") } },
    ) {
        if (task.canStart) SettingsButton("Run now", "Run now: ${task.name}", isEnabled = !task.isRunning, onClick = onStart)
    }
}

internal fun Instant.toLocalText(): String = Date(toEpochMilliseconds()).toLocaleString()
