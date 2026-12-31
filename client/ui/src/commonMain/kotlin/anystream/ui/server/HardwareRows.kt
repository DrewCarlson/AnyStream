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
package anystream.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.models.api.HardwareStatus
import anystream.presentation.server.CodecState
import anystream.presentation.server.HardwareModel
import anystream.presentation.server.acceleratorLabel
import anystream.presentation.server.codecNotes
import anystream.presentation.server.codecRows
import anystream.presentation.server.hardwareCheckLabel
import anystream.presentation.server.summary
import anystream.presentation.server.usesCpu
import anystream.ui.settings.ActionRow
import anystream.ui.settings.InfoRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.pages.RowLine
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys
import anystream.ui.util.scrollsVertically
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus

private const val SHOWN_FAILURES = 5

/** Accelerators and recent transcoding failures. */
@Composable
internal fun HardwareRows(model: HardwareModel) {
    Column {
        val hardware = model.hardware
        if (hardware != null) {
            hardware.summary?.let { summary ->
                if (hardware.usesCpu) {
                    InfoRow("CPU", listOf(summary), leading = { Icon(Icons.Rounded.Memory, null) })
                } else {
                    SettingsMessage(summary, Modifier.padding(vertical = Space.xs))
                }
            }
            if (hardware.isEnabled) {
                hardware.devices.forEachIndexed { index, device ->
                    if (index > 0) RowLine()
                    DeviceRow(hardware, device)
                }
                if (hardware.devices.isNotEmpty() || hardware.summary != null) RowLine()
                // It stays while it checks, as it has the focus then.
                ActionRow("Check again", { if (!hardware.isDetecting) model.onCheckAgain() })
                hardware.failures.take(SHOWN_FAILURES).forEach {
                    RowLine()
                    FailureRow(it)
                }
            }
        } else if (!model.hasFailed) {
            LoadingRows(count = 1)
        }
        model.problem?.let { SettingsMessage(it, Modifier.padding(vertical = Space.xs)) }
        if (model.hasFailed) RetryMessage("Couldn't load your hardware.", model.onRetry)
    }
}

@Composable
private fun DeviceRow(
    hardware: HardwareStatus,
    device: HardwareDeviceStatus,
) = Column {
    var showsDetails by remember(device.id) { mutableStateOf(false) }
    val icon = when (device.isIntegrated) {
        true -> Icons.Rounded.Memory
        false -> Icons.Rounded.DeveloperBoard
        null -> Icons.Rounded.Videocam
    }
    InfoRow(
        title = device.name,
        leading = { Icon(icon, null) },
        details = listOfNotNull(device.acceleratorLabel, device.summary.takeIf { device.isWorking }),
        problem = device.summary.takeUnless { device.isWorking },
        action = if (device.problems.isEmpty()) {
            null
        } else {
            {
                TextButton(onClick = { showsDetails = true }) {
                    Text("Check details (${device.problems.size})", color = MaterialTheme.colorScheme.onSurface)
                }
            }
        },
    )
    if (device.isWorking) {
        val rows = hardware.codecRows(device)
        Column(Modifier.padding(horizontal = Space.m, vertical = Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            CodecLine("Codec", { Text("Decoding", style = MaterialTheme.typography.labelMedium) }) {
                Text("Encoding", style = MaterialTheme.typography.labelMedium)
            }
            rows.forEach { row ->
                RowLine(start = 0.dp)
                CodecLine(row.name, { CodecLabel(row.decoding, row.depths) }) { CodecLabel(row.encoding) }
            }
            hardware.codecNotes(rows).forEach { note ->
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (showsDetails && device.problems.isNotEmpty()) {
        HardwareCheckDialog(device) { showsDetails = false }
    }
}

@Composable
private fun HardwareCheckDialog(
    device: HardwareDeviceStatus,
    onClose: () -> Unit,
) {
    val checks = device.problems
    var selected by remember(device.id) { mutableStateOf<String?>(null) }
    val check = checks.keys.singleOrNull() ?: selected?.takeIf { it in checks }
    val canGoBack = check != null && checks.size > 1
    AlertDialog(
        onDismissRequest = { if (canGoBack) selected = null else onClose() },
        modifier = Modifier.arrowKeys(),
        title = { Text(check?.let(::hardwareCheckLabel) ?: "Hardware check details") },
        text = {
            key(check) {
                Column(Modifier.scrollsVertically(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(device.name, style = MaterialTheme.typography.labelMedium)
                    if (check == null) {
                        checks.keys.forEach { name ->
                            ActionRow(hardwareCheckLabel(name), { selected = name })
                        }
                    } else {
                        SelectionContainer {
                            Text(
                                checks.getValue(check),
                                modifier = Modifier.fillMaxWidth().scrollsWithKeys(),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose, modifier = Modifier.takesFocus()) { Text("Close") }
        },
        dismissButton = {
            if (canGoBack) TextButton(onClick = { selected = null }) { Text("All checks") }
        },
    )
}

@Composable
private fun CodecLine(
    name: String,
    decoding: @Composable () -> Unit,
    encoding: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(name, Modifier.weight(0.24f), style = MaterialTheme.typography.labelMedium)
        Column(Modifier.weight(0.38f)) { decoding() }
        Column(Modifier.weight(0.38f)) { encoding() }
    }
}

@Composable
private fun CodecLabel(
    state: CodecState,
    depths: String? = null,
) = Column {
    val color = when (state) {
        CodecState.ENABLED -> Color(0xFF7CDBB8)
        CodecState.DISABLED -> Color(0xFFEFC686)
        CodecState.FAILED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    if (depths == null || state == CodecState.DISABLED || state == CodecState.CHECKING) {
        Text(state.label, color = color, style = MaterialTheme.typography.bodySmall)
    }
    if (depths != null && state != CodecState.CHECKING) Text(depths, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun FailureRow(failure: HardwareFailure) {
    InfoRow(title = failure.fileName, details = listOf("Transcoded by the CPU instead", failure.reason))
}
