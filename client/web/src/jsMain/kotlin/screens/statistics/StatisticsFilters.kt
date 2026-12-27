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
package anystream.screens.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.Chips
import anystream.components.Dialog
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.EscapeEffect
import anystream.components.IconButton
import anystream.components.RemovableChip
import anystream.components.activity.BiIcon
import anystream.models.api.StatsKind
import anystream.models.api.StatsOptions
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.beforeText
import anystream.presentation.statistics.label
import anystream.presentation.statistics.pathLabel
import anystream.util.ExternalClickMask
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement

private val PRESETS = listOf(StatsRange.AllTime) + listOf(7, 30, 90, 365).map { StatsRange.Last(it) }
private const val MONTHS_OF_YEAR = 12

/** The time, the media, the device and the measure. In small windows only the time stays outside of a dialog. */
@Composable
internal fun StatsFilterRow(
    model: StatsPageModel,
    isNarrow: Boolean,
) {
    Div({
        classes("as-stats-filters")
        attr("role", "group")
        attr("aria-label", "Filters")
    }) {
        if (model.hasLongHistory) TimeControl(model)
        if (isNarrow) {
            FiltersButton(model)
        } else {
            MediaSelect(model)
            DeviceSelect(model)
            if (model.hasLongHistory && model.place.titleId == null) CompareButton(model)
            Div({ classes("as-stats-measure") }) { MeasureControl(model) }
        }
    }
}

@Composable
private fun TimeControl(model: StatsPageModel) {
    var isOpen by remember { mutableStateOf(false) }
    var button by remember { mutableStateOf<HTMLElement?>(null) }
    val range = model.filter.range

    fun close() {
        isOpen = false
        button?.focus()
    }

    fun choose(other: StatsRange) {
        close()
        model.onAction(StatsAction.SetRange(other))
    }
    val hasSteps = range.moved(1) != null
    Div({ classes("as-stats-time") }) {
        if (hasSteps) {
            IconButton("bi-chevron-left", "Before", isEnabled = model.canStepBack) { model.onAction(StatsAction.Step(-1)) }
        }
        Button({
            classes("as-stats-control")
            type(ButtonType.Button)
            attr("aria-haspopup", "dialog")
            attr("aria-expanded", "$isOpen")
            attr("aria-label", "Time: ${range.label}")
            ref { element ->
                button = element
                onDispose { button = null }
            }
            onClick { isOpen = !isOpen }
        }) {
            BiIcon("bi-calendar3")
            B { Text(range.label) }
            BiIcon("bi-chevron-down")
        }
        if (hasSteps) {
            IconButton("bi-chevron-right", "After", isEnabled = model.canStepForward) { model.onAction(StatsAction.Step(1)) }
        }
        if (isOpen) {
            EscapeEffect(onEscape = ::close)
            RangePanel(
                range = range,
                first = model.options?.first ?: model.today,
                today = model.today,
                onSelect = ::choose,
                onClose = { isOpen = false },
            )
        }
    }
}

@Composable
private fun RangePanel(
    range: StatsRange,
    first: LocalDate,
    today: LocalDate,
    onSelect: (StatsRange) -> Unit,
    onClose: () -> Unit,
) {
    Div({
        classes("as-stats-range")
        attr("role", "dialog")
        attr("aria-label", "Choose a time")
    }) {
        DisposableEffect(Unit) {
            // The button closes it too, so a click there isn't outside.
            val mask = ExternalClickMask(scopeElement.parentElement as HTMLElement) { onClose() }
            mask.attachListener()
            ((scopeElement.querySelector("[aria-pressed=true]") ?: scopeElement.querySelector("button")) as? HTMLElement)?.focus()
            onDispose { mask.detachListener() }
        }
        Div({ classes("as-stats-presets") }) {
            PRESETS.forEach { preset -> RangeButton(preset, range, onSelect = onSelect) }
        }
        Div({ classes("as-stats-dates") }) {
            YearPicker(range, first, today, onSelect)
            CustomRange(range, first, today, onSelect)
        }
    }
}

@Composable
private fun RangeButton(
    range: StatsRange,
    current: StatsRange,
    text: String = range.label,
    description: String? = null,
    isEnabled: Boolean = true,
    onSelect: (StatsRange) -> Unit,
) {
    Button({
        type(ButtonType.Button)
        attr("aria-pressed", "${range == current}")
        if (description != null) attr("aria-label", description)
        if (!isEnabled) disabled()
        onClick { onSelect(range) }
    }) { Text(text) }
}

@Composable
private fun YearPicker(
    range: StatsRange,
    first: LocalDate,
    today: LocalDate,
    onSelect: (StatsRange) -> Unit,
) {
    var year by remember { mutableIntStateOf((range.days(today)?.endInclusive ?: today).year.coerceIn(first.year, today.year)) }
    Div({ classes("as-stats-years") }) {
        IconButton("bi-chevron-left", "Previous year", isEnabled = year > first.year) { year -= 1 }
        RangeButton(StatsRange.Year(year), range, "All of $year", onSelect = onSelect)
        IconButton("bi-chevron-right", "Next year", isEnabled = year < today.year) { year += 1 }
    }
    Div({ classes("as-stats-month-buttons") }) {
        (1..MONTHS_OF_YEAR).forEach { month ->
            val date = LocalDate(year, month, 1)
            RangeButton(
                range = StatsRange.Month(year, month),
                current = range,
                text = date.shortMonthName,
                description = StatsRange.Month(year, month).label,
                isEnabled = date <= today && date >= LocalDate(first.year, first.month.number, 1),
                onSelect = onSelect,
            )
        }
    }
}

/** From one day to another. */
@Composable
private fun CustomRange(
    range: StatsRange,
    first: LocalDate,
    today: LocalDate,
    onSelect: (StatsRange) -> Unit,
) {
    var from by remember { mutableStateOf<HTMLInputElement?>(null) }
    var to by remember { mutableStateOf<HTMLInputElement?>(null) }
    val days = range.days(today) ?: first..today

    fun apply() {
        // The browser only sends complete dates.
        val dates = listOfNotNull(from?.value, to?.value).mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (dates.size == 2) onSelect(StatsRange.of(dates.min(), minOf(dates.max(), today)))
    }
    Form(attrs = {
        onSubmit { event ->
            event.preventDefault()
            apply()
        }
    }) {
        // The browser doesn't send a form with a date that can't be chosen.
        DateField("From", days.start.coerceIn(first, today), first, today) { from = it }
        DateField("To", days.endInclusive.coerceIn(first, today), first, today) { to = it }
        Button({
            classes("as-btn-secondary")
            type(ButtonType.Submit)
        }) { Text("Apply") }
    }
}

@Composable
private fun DateField(
    label: String,
    date: LocalDate,
    first: LocalDate,
    today: LocalDate,
    onElement: (HTMLInputElement?) -> Unit,
) {
    Label {
        Span { Text(label) }
        Input(InputType.Date) {
            classes("form-control")
            defaultValue("$date")
            attr("min", "$first")
            attr("max", "$today")
            attr("required", "")
            ref { element ->
                onElement(element)
                onDispose { onElement(null) }
            }
        }
    }
}

@Composable
internal fun <T> StatsSelect(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    isLimited: Boolean,
    onSelect: (T) -> Unit,
) {
    Select({
        classes("form-select", "as-stats-select")
        if (isLimited) classes("is-active")
        attr("aria-label", label)
        onChange { event ->
            event.value
                ?.toIntOrNull()
                ?.let(options::getOrNull)
                ?.let { onSelect(it.first) }
        }
    }) {
        options.forEachIndexed { index, (value, name) ->
            Option("$index", { if (value == selected) selected() }) { Text(name) }
        }
        // The browser ignores the selected attribute once the user has chosen.
        val selectedIndex = options.indexOfFirst { it.first == selected }
        DisposableEffect(selectedIndex, options) {
            scopeElement.selectedIndex = selectedIndex
            onDispose { }
        }
    }
}

/** Kinds, and for the server also its libraries. Null when there is nothing to choose. */
private fun StatsPageModel.mediaChoices(): List<Pair<Any?, String>>? {
    val options = options ?: return null
    if (place.titleId != null) return null
    val kinds: List<Pair<Any?, String>> = if (options.kinds.size > 1) options.kinds.map { it to it.label } else emptyList()
    val hasLibraries = isServer && options.libraries.size > 1
    val libraries: List<Pair<Any?, String>> = if (hasLibraries) options.libraries.map { it.id to it.name } else emptyList()
    return (listOf<Pair<Any?, String>>(null to StatsText.ALL_MEDIA) + kinds + libraries).takeIf { it.size > 1 }
}

@Composable
private fun MediaSelect(model: StatsPageModel) {
    val choices = remember(model.options, model.place.titleId) { model.mediaChoices() } ?: return
    val filter = model.filter
    StatsSelect("Media", choices, filter.kind ?: filter.libraryId, filter.kind != null || filter.libraryId != null) { choice ->
        val library = model.options
            ?.libraries
            ?.firstOrNull { it.id == choice }
            ?.id
        model.onAction(StatsAction.SetFilter(filter.copy(kind = choice as? StatsKind, libraryId = library)))
    }
}

private val StatsOptions?.hasDevices: Boolean get() = (this?.devices?.size ?: 0) > 1

@Composable
private fun DeviceSelect(model: StatsPageModel) {
    if (!model.options.hasDevices) return
    val devices = model.options?.devices.orEmpty()
    val choices = remember(devices) { listOf<Pair<String?, String>>(null to StatsText.ALL_DEVICES) + devices.map { it to it } }
    StatsSelect("Device", choices, model.filter.device, model.filter.device != null) { device ->
        model.onAction(StatsAction.SetFilter(model.filter.copy(device = device)))
    }
}

/** Like "Compare with 2025". */
private val StatsPageModel.compareText: String
    get() = filter.range.beforeText(today)?.let { "Compare with $it" } ?: StatsText.COMPARE_WITH_BEFORE

@Composable
private fun CompareButton(model: StatsPageModel) {
    Button({
        classes("as-stats-control")
        type(ButtonType.Button)
        attr("aria-pressed", "${model.filter.compares && model.canCompare}")
        attr("aria-label", model.compareText)
        attr("title", model.compareText)
        if (!model.canCompare) disabled()
        onClick { model.onAction(StatsAction.SetCompares(!model.filter.compares)) }
    }) {
        BiIcon("bi-arrow-left-right")
        Text(StatsText.COMPARE)
    }
}

/** One of a few choices that exclude each other. */
@Composable
internal fun <T> StatsSwitch(
    label: String,
    choices: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Div({
        classes("as-stats-switch")
        attr("role", "group")
        attr("aria-label", label)
    }) {
        choices.forEach { (value, name) ->
            Button({
                type(ButtonType.Button)
                attr("aria-pressed", "${value == selected}")
                onClick { onSelect(value) }
            }) { Text(name) }
        }
    }
}

@Composable
private fun MeasureControl(model: StatsPageModel) {
    val measure = model.filter.measure
    val selected = if (measure in model.measures) measure else measure.ofTitle
    StatsSwitch("Measure", model.measures.map { it to it.label }, selected) { model.onAction(StatsAction.SetMeasure(it)) }
}

@Composable
private fun FiltersButton(model: StatsPageModel) {
    var isOpen by remember { mutableStateOf(false) }
    val count = model.filter.chosenCount
    Button({
        classes("as-stats-control")
        type(ButtonType.Button)
        attr("aria-haspopup", "dialog")
        onClick { isOpen = true }
    }) {
        BiIcon("bi-sliders")
        Text(if (count == 0) "Filters" else "Filters · $count")
    }
    if (!isOpen) return
    Dialog("Filters", { isOpen = false }) {
        Div({ classes("as-stats-sheet") }) {
            SheetRow("Measure") { MeasureControl(model) }
            if (model.mediaChoices() != null) SheetRow("Media") { MediaSelect(model) }
            if (model.options.hasDevices) SheetRow("Device") { DeviceSelect(model) }
            if (model.hasLongHistory && model.place.titleId == null) {
                Label(attrs = { classes("as-stats-sheet-row") }) {
                    Span { Text(model.compareText) }
                    Div({ classes("form-check", "form-switch") }) {
                        CheckboxInput(model.filter.compares && model.canCompare) {
                            classes("form-check-input")
                            attr("role", "switch")
                            if (!model.canCompare) disabled()
                            onChange { model.onAction(StatsAction.SetCompares(it.value)) }
                        }
                    }
                }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { isOpen = false }
            }) { Text("Done") }
        }
    }
}

@Composable
private fun SheetRow(
    label: String,
    content: @Composable () -> Unit,
) {
    Div({ classes("as-stats-sheet-row") }) {
        Span({ attr("aria-hidden", "true") }) { Text(label) }
        content()
    }
}

/** What was chosen by pressing a part of a chart. */
@Composable
internal fun StatsFilterChips(model: StatsPageModel) {
    if (model.chips.isEmpty()) return
    Div({ classes("as-stats-chips") }) {
        Chips("Active filters") {
            model.chips.forEach { chip ->
                key(chip.kind) { RemovableChip(chip.label) { model.onAction(StatsAction.RemoveChip(chip.kind)) } }
            }
            if (model.chips.size > 1) {
                Button({
                    classes("as-chip-action")
                    type(ButtonType.Button)
                    onClick { model.onAction(StatsAction.ClearChips) }
                }) { Text(StatsText.CLEAR_ALL) }
            }
        }
    }
}

/** From all time down to what is shown. */
@Composable
internal fun StatsPath(model: StatsPageModel) {
    val path = model.filter.range.path()
    if (path.size < 2) return
    Nav({
        classes("as-stats-path")
        attr("aria-label", "Time")
    }) {
        path.forEachIndexed { index, range ->
            key(range) {
                if (index == path.lastIndex) {
                    Span({ attr("aria-current", "true") }) { Text(range.pathLabel) }
                } else {
                    Button({
                        type(ButtonType.Button)
                        onClick { model.onAction(StatsAction.OpenRange(range)) }
                    }) { Text(range.pathLabel) }
                    BiIcon("bi-chevron-right")
                }
            }
        }
    }
}

/** Shown when the filters and the time have nothing. */
@Composable
internal fun NothingFits(model: StatsPageModel) {
    if (!model.hasFilters) {
        EmptyState("bi-bar-chart", StatsText.NO_HISTORY)
        return
    }
    EmptyState(
        icon = "bi-calendar-x",
        title = StatsText.NOTHING_FITS,
        body = StatsText.TRY_FEWER_FILTERS,
        action = EmptyAction(StatsText.RESET_FILTERS) { model.onAction(StatsAction.ResetFilters) },
    )
}
