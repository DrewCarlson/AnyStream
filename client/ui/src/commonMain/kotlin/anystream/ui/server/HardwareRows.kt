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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.presentation.server.HardwareModel
import anystream.presentation.server.summary
import anystream.ui.settings.ActionRow
import anystream.ui.settings.InfoRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.pages.RowLine
import anystream.ui.theme.Space

private const val SHOWN_FAILURES = 5

/** The graphics cards for the inside of a group, and which videos they couldn't transcode. */
@Composable
internal fun HardwareRows(model: HardwareModel) {
    Column {
        val hardware = model.hardware
        if (hardware != null) {
            hardware.summary?.let { SettingsMessage(it, Modifier.padding(vertical = Space.xs)) }
            if (hardware.isEnabled) {
                hardware.devices.forEachIndexed { index, device ->
                    if (index > 0) RowLine()
                    DeviceRow(device)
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
private fun DeviceRow(device: HardwareDeviceStatus) {
    InfoRow(
        title = device.name,
        details = listOf(device.summary).filter { device.isWorking },
        problem = device.summary.takeUnless { device.isWorking },
    )
}

@Composable
private fun FailureRow(failure: HardwareFailure) {
    InfoRow(title = failure.fileName, details = listOf("Transcoded by the CPU instead", failure.reason))
}
