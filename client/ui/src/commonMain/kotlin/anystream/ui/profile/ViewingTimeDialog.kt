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
package anystream.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import anystream.models.api.EXTRA_VIEWING_MINUTES
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingTime
import anystream.presentation.profile.ViewingTimeModel
import anystream.presentation.profile.WEEKDAYS
import anystream.presentation.profile.fromOptions
import anystream.presentation.profile.maxMinutesOptions
import anystream.presentation.profile.startingAt
import anystream.presentation.profile.untilOptions
import anystream.ui.settings.ActionRow
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys

/** How long and when a managed profile can watch, for the user who manages it. */
@Composable
internal fun ViewingTimeDialog(model: ViewingTimeModel) {
    val viewingTime = model.viewingTime
    AlertDialog(
        onDismissRequest = model.onClose,
        modifier = Modifier.arrowKeys(),
        title = { Text("Viewing time of ${model.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                model.failure?.let { SettingsMessage(it, isError = true) }
                when {
                    viewingTime != null -> ViewingTimeFields(model, viewingTime)
                    model.failure == null -> LoadingRows(count = 7)
                }
            }
        },
        confirmButton = {
            if (viewingTime == null && model.failure != null) {
                TextButton(onClick = model.onRetry) { Text("Try again") }
            } else {
                TextButton(onClick = model.onSave, enabled = viewingTime != null && !model.isBusy) { Text("Save") }
            }
        },
        dismissButton = { TextButton(onClick = model.onClose) { Text("Cancel") } },
    )
}

@Composable
private fun ViewingTimeFields(
    model: ViewingTimeModel,
    viewingTime: ViewingTime,
) {
    var openDay by remember { mutableStateOf<Int?>(null) }
    Column {
        Text(
            text = viewingTime.label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (viewingTime.minutesLeft != null) {
            Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                EXTRA_VIEWING_MINUTES.forEach { minutes ->
                    OutlinedButton(onClick = { model.onExtend(minutes) }, enabled = model.canExtend) { Text("$minutes min more") }
                }
            }
        }
        model.days.forEachIndexed { index, day ->
            ExpandableRow(
                label = WEEKDAYS[index],
                isExpanded = openDay == index,
                onClick = { openDay = index.takeIf { it != openDay } },
                value = day.label,
                isFirst = index == 0,
            )
            if (openDay == index) DayFields(day, isEnabled = !model.isBusy) { model.onDayChange(index, it) }
        }
        if (model.canCopyMonday) ActionRow("Use Monday for all days", model.onCopyMonday)
        SettingsMessage("The times are those of ${model.timeZone}. Music and audiobooks can always be played.")
        model.pinHint?.let { SettingsMessage(it) }
        model.otherTimeZone?.let { ActionRow("Use the time zone $it", model.onUseOtherTimeZone) }
    }
}

@Composable
private fun DayFields(
    day: ViewingDay,
    isEnabled: Boolean,
    onChange: (ViewingDay) -> Unit,
) {
    ChoiceRow("Time per day", null, day.maxMinutesOptions, day.maxMinutes, isEnabled, { onChange(day.copy(maxMinutes = it)) })
    ChoiceRow("From", null, day.fromOptions, day.fromMinute, isEnabled, { onChange(day.startingAt(it)) })
    ChoiceRow("Until", null, day.untilOptions, day.untilMinute, isEnabled, { onChange(day.copy(untilMinute = it)) })
}
