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
import anystream.components.ControlSelect
import anystream.components.Dialog
import anystream.components.ErrorBar
import anystream.models.api.EXTRA_VIEWING_MINUTES
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingTime
import anystream.presentation.profile.ViewingTimeModel
import anystream.presentation.profile.WEEKDAYS
import anystream.presentation.profile.fromOptions
import anystream.presentation.profile.maxMinutesOptions
import anystream.presentation.profile.startingAt
import anystream.presentation.profile.untilOptions
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text

/** How long and when a managed profile can watch, for the user who manages it. */
@Composable
internal fun ViewingTimeDialog(model: ViewingTimeModel) {
    val viewingTime = model.viewingTime
    Dialog("Viewing time for ${model.name}", model.onClose) {
        when {
            viewingTime != null -> {
                TodayRow(model, viewingTime)
                model.days.forEachIndexed { index, day -> DayRow(WEEKDAYS[index], day) { model.onDayChange(index, it) } }
                if (model.canCopyMonday) SettingsButton("Copy Monday to all days", onClick = model.onCopyMonday)
                P({ classes("small", "text-secondary", "mt-3") }) {
                    Text("Times are in the ${model.timeZone} time zone. Music and audiobooks are always allowed.")
                }
                model.pinHint?.let { P({ classes("small", "text-secondary") }) { Text(it) } }
                model.otherTimeZone?.let { SettingsButton("Use the $it time zone", onClick = model.onUseOtherTimeZone) }
                model.failure?.let { FormMessage(it, isError = true) }
            }

            model.failure != null -> {
                ErrorBar(model.failure.orEmpty(), model.onRetry)
            }

            else -> {
                LoadingText()
            }
        }
        Div({ classes("d-flex", "justify-content-end", "gap-2", "mt-3") }) {
            SettingsButton("Cancel", onClick = model.onClose)
            Button({
                type(ButtonType.Button)
                classes("as-btn-primary")
                if (viewingTime == null || model.isBusy) disabled()
                onClick { model.onSave() }
            }) { Text("Save") }
        }
    }
}

@Composable
private fun TodayRow(
    model: ViewingTimeModel,
    viewingTime: ViewingTime,
) {
    Div({ classes("as-setting-row") }) {
        Div({
            classes("as-setting-text")
            attr("role", "status")
        }) { Text(viewingTime.label) }
        if (viewingTime.minutesLeft != null) {
            EXTRA_VIEWING_MINUTES.forEach { minutes ->
                SettingsButton("+$minutes min", "$minutes minutes more today", isEnabled = model.canExtend) { model.onExtend(minutes) }
            }
        }
    }
}

@Composable
private fun DayRow(
    name: String,
    day: ViewingDay,
    onChange: (ViewingDay) -> Unit,
) {
    Div({
        classes("as-setting-row")
        attr("role", "group")
        attr("aria-label", name)
    }) {
        Div({ classes("as-setting-text", "as-setting-label") }) { Text(name) }
        ControlSelect("Time", day.maxMinutesOptions, day.maxMinutes) { onChange(day.copy(maxMinutes = it)) }
        ControlSelect("From", day.fromOptions, day.fromMinute) { onChange(day.startingAt(it)) }
        ControlSelect("Until", day.untilOptions, day.untilMinute) { onChange(day.copy(untilMinute = it)) }
    }
}
