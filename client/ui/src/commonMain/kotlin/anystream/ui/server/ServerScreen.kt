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
package anystream.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.models.api.ServerTask
import anystream.presentation.newepisodes.toBadge
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.ServerScreenModel
import anystream.presentation.server.status
import anystream.presentation.server.summary
import anystream.routing.ServerPage
import anystream.ui.components.Avatar
import anystream.ui.components.MessageBar
import anystream.ui.settings.ActionRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.SettingsScreen
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus
import kotlin.time.Clock

private const val SHOWN_FAILURES = 5

/** What administrators need on the go. */
@Composable
internal fun ServerScreen(
    model: ServerScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (model) {
        is ServerScreenModel.Overview -> ServerSettings("Server", model.feedback, onBackClick, modifier) { OverviewRows(model) }

        is ServerScreenModel.Conversion -> ServerSettings(ServerPage.CONVERSION.title, model.feedback, onBackClick, modifier) {
            ConversionRows(model)
        }

        is ServerScreenModel.Libraries -> ServerSettings(ServerPage.LIBRARIES.title, model.feedback, onBackClick, modifier) {
            LibraryRows(model)
        }

        is ServerScreenModel.Storage -> ServerPageBox(model.feedback, modifier) { StorageList(model, onMediaClick, onBackClick) }

        is ServerScreenModel.Problems -> ServerPageBox(model.feedback, modifier) { ProblemList(model, onMediaClick, onBackClick) }

        is ServerScreenModel.Tasks -> ServerSettings(ServerPage.TASKS.title, model.feedback, onBackClick, modifier) { TaskRows(model) }

        is ServerScreenModel.Users -> ServerSettings(ServerPage.USERS.title, model.feedback, onBackClick, modifier) { UserRows(model) }
    }
}

@Composable
private fun ServerPageBox(
    feedback: ServerFeedback,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier.fillMaxSize()) {
        content()
        MessageBar(feedback.message, feedback.onShown, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun ServerSettings(
    title: String,
    feedback: ServerFeedback,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    ServerPageBox(feedback, modifier) { SettingsScreen(title, onBackClick, content = content) }
}

private val ServerPage.icon: ImageVector
    get() = when (this) {
        ServerPage.CONVERSION -> Icons.Rounded.Memory
        ServerPage.LIBRARIES -> Icons.Rounded.VideoLibrary
        ServerPage.STORAGE -> Icons.Rounded.Storage
        ServerPage.PROBLEMS -> Icons.Rounded.Flag
        ServerPage.TASKS -> Icons.Rounded.Schedule
        ServerPage.USERS -> Icons.Rounded.Person
    }

@Composable
private fun OverviewRows(model: ServerScreenModel.Overview) {
    model.playing?.let { playing ->
        SettingsGroup("Playing now") { PlayingRows(playing, emptyMessage = "Nothing is playing.") }
    }
    SettingsGroup(title = null) {
        model.pages.forEachIndexed { index, page ->
            NavigationRow(
                label = page.title,
                onClick = { model.onPageClicked(page) },
                icon = page.icon,
                badge = if (page == ServerPage.PROBLEMS) model.openProblemCount.toBadge() else null,
                isFirst = index == 0,
            )
        }
    }
}

@Composable
private fun PlayingRows(
    model: PlayingModel,
    emptyMessage: String,
) {
    var stopped by remember { mutableStateOf<PlayingSession?>(null) }
    val sessions = model.sessions
    when {
        sessions == null && model.hasFailed -> RetryMessage("Couldn't load what is playing.", model.onRetry)
        sessions == null -> LoadingRows(count = 1)
        sessions.isEmpty() -> SettingsMessage(emptyMessage, Modifier.padding(vertical = Space.xs))
        else -> sessions.forEach { session -> PlayingRow(session, onStop = { stopped = session }) }
    }
    stopped?.let { session ->
        AlertDialog(
            onDismissRequest = { stopped = null },
            modifier = Modifier.arrowKeys(),
            title = { Text("Stop ${session.title}?") },
            text = { Text("It ends for ${session.user?.displayName ?: "the user"}, who can start it again.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        stopped = null
                        model.onStop(session)
                    },
                ) { Text("Stop") }
            },
            dismissButton = { TextButton(onClick = { stopped = null }, modifier = Modifier.takesFocus()) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PlayingRow(
    session: PlayingSession,
    onStop: () -> Unit,
) {
    Column {
        ServerRow(
            title = session.title,
            details = listOfNotNull(session.details, session.method),
            leading = { Avatar(session.user, size = 40.dp) },
        ) {
            TextButton(
                onClick = onStop,
                modifier = Modifier.semantics { contentDescription = "Stop ${session.title} for ${session.user?.displayName}" },
            ) { Text("Stop") }
        }
        session.progress?.let { progress ->
            LinearProgressIndicator(
                progress = { progress },
                drawStopIndicator = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.m)
                    .padding(bottom = Space.xs)
                    .clearAndSetSemantics {},
            )
        }
    }
}

@Composable
private fun ConversionRows(model: ServerScreenModel.Conversion) {
    SettingsGroup("Converting now") { PlayingRows(model.playing, emptyMessage = "Nothing is converted, all players get the original.") }
    val hardware = model.hardware
    SettingsGroup("Graphics hardware") {
        when {
            hardware != null -> {
                hardware.summary?.let { SettingsMessage(it, Modifier.padding(vertical = Space.xs)) }
                if (hardware.isEnabled) hardware.devices.forEach { DeviceRow(it) }
                if (hardware.isEnabled && !hardware.isDetecting) ActionRow("Check again", model.onCheckAgain)
            }

            !model.hasFailed -> {
                LoadingRows(count = 1)
            }
        }
        if (model.hasFailed) RetryMessage("Couldn't load the hardware.", model.onRetry)
    }
    val failures = hardware?.failures.orEmpty().take(SHOWN_FAILURES)
    if (failures.isNotEmpty()) {
        SettingsGroup("Recent failures", description = "The processor took over what the hardware couldn't convert.") {
            failures.forEach { FailureRow(it) }
        }
    }
}

@Composable
private fun DeviceRow(device: HardwareDeviceStatus) {
    ServerRow(
        title = device.name,
        details = listOf(device.summary).filter { device.isWorking },
        problem = device.summary.takeUnless { device.isWorking },
    )
}

@Composable
private fun FailureRow(failure: HardwareFailure) {
    ServerRow(title = failure.fileName, details = listOf(failure.reason))
}

@Composable
private fun TaskRows(model: ServerScreenModel.Tasks) {
    SettingsGroup(title = null, description = "What the server does by itself.") {
        val tasks = model.tasks
        if (tasks == null && !model.hasFailed) LoadingRows(count = 4)
        tasks.orEmpty().forEachIndexed { index, task -> TaskRow(task, onStart = { model.onStart(task) }, isFirst = index == 0) }
        if (model.hasFailed) RetryMessage("Couldn't load the tasks.", model.onRetry, isFirst = tasks == null)
    }
}

@Composable
private fun TaskRow(
    task: ServerTask,
    onStart: () -> Unit,
    isFirst: Boolean,
) {
    ServerRow(
        title = task.name,
        details = listOf(task.description, task.status(Clock.System.now())),
        problem = task.problem?.let { "Failed the last time: $it" },
        isFirst = isFirst,
    ) {
        if (task.canStart && !task.isRunning) {
            TextButton(onClick = onStart, modifier = Modifier.semantics { contentDescription = "Run ${task.name} now" }) { Text("Run now") }
        }
    }
}

/** Something to read, with at most one action. */
@Composable
internal fun ServerRow(
    title: String,
    details: List<String>,
    modifier: Modifier = Modifier,
    problem: String? = null,
    isFirst: Boolean = false,
    leading: @Composable () -> Unit = {},
    action: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = Space.m, end = Space.xxs, top = Space.s, bottom = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Column(
            modifier = Modifier.weight(1f).scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            details.forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        action()
    }
}
