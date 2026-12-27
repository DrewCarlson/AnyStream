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
package anystream.ui.forms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.models.api.SettingOption
import anystream.models.api.formatSettingHours
import anystream.presentation.settings.pages.SettingControl
import anystream.ui.theme.Space

private const val ALL_DAY = "all"
private const val BETWEEN = "between"
private const val HOURS = 24

/** What is suggested after "All day": the night. */
private const val FIRST_START = 22
private const val FIRST_END = 6

private fun hourText(hour: Int): String = formatSettingHours(hour, hour).substringBefore('-')

private const val START = "/start"
private const val END = "/end"

/** Whether [open] is one of the two lists that [HoursInput] opens for a field. */
internal fun isHourList(
    open: String,
    row: String,
): Boolean = open == row + START || open == row + END

/** All day, or from one hour to another one. */
@Composable
internal fun HoursInput(
    row: String,
    control: SettingControl.Hours,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    val frame = LocalFormFrame.current
    val hours = control.hours
    OptionList(
        options = listOf(SettingOption(ALL_DAY, control.allDay), SettingOption(BETWEEN, "Between")),
        selected = if (hours == null) ALL_DAY else BETWEEN,
        onChoose = {
            when {
                it == ALL_DAY -> onChange("")
                hours == null -> onChange(formatSettingHours(FIRST_START, FIRST_END))
            }
        },
    )
    if (hours != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            PickRow("From", hourText(hours.first), { frame?.open(row + START) }, Modifier.weight(1f))
            PickRow("To", hourText(hours.second), { frame?.open(row + END) }, Modifier.weight(1f))
        }
    }
}

/** All hours, instead of the form. */
@Composable
internal fun HourList(
    open: String,
    hours: Pair<Int, Int>,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val frame = LocalFormFrame.current ?: return
    val isStart = open.endsWith(START)
    FormPartEffect(FormPart(open, if (isStart) "From" else "To", PartButton.NONE), onBack = frame::close)
    OptionList(
        options = List(HOURS) { SettingOption("$it", hourText(it)) },
        selected = "${if (isStart) hours.first else hours.second}",
        onChoose = {
            val hour = it.toInt()
            onChange(if (isStart) formatSettingHours(hour, hours.second) else formatSettingHours(hours.first, hour))
            frame.close()
        },
        modifier = modifier,
    )
}
