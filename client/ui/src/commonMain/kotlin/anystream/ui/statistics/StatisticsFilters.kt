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
package anystream.ui.statistics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import anystream.models.MediaKind
import anystream.models.api.StatsOptions
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsFilter
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.beforeText
import anystream.presentation.statistics.label
import anystream.presentation.statistics.pathLabel
import anystream.ui.components.ActionMenu
import anystream.ui.components.BottomSheet
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MenuRow
import anystream.ui.components.RemovableChip
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SheetTitle
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.ToggleRow
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

private val LAST_DAYS = listOf(7, 30, 90, 365)

/** What the statistics are limited to. On narrow screens and TVs only the time is always visible, it is changed the most. */
@Composable
internal fun FilterRow(
    model: StatsPageModel,
    modifier: Modifier = Modifier,
) {
    val hasAll = hasWideFilters
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        RangeButtons(model)
        if (hasAll) {
            AllFilters(model)
            if (windowSize == WindowSize.LARGE) Spacer(Modifier.weight(1f))
            SegmentChoice(
                label = "Measure",
                options = model.measures.map { it to it.label },
                selected = model.shownMeasure,
                onSelect = { model.onAction(StatsAction.SetMeasure(it)) },
            )
        } else {
            FilterSheetButton(model)
        }
    }
}

/** Different titles can't be counted on the page of one. */
private val StatsPageModel.shownMeasure get() = filter.measure.takeIf { it in measures } ?: measures.last()

@Composable
private fun RangeButtons(model: StatsPageModel) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val range = model.filter.range
    val hasSteps = range is StatsRange.Year || range is StatsRange.Month || range is StatsRange.Day
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (hasSteps) {
            RoundIconButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                label = "Before",
                onClick = { model.onAction(StatsAction.Step(-1)) },
                isFilled = false,
                isEnabled = model.canStepBack,
            )
        }
        FilterButton(
            label = range.label,
            icon = Icons.Rounded.CalendarMonth,
            onClick = { isOpen = true },
            description = "Time: ${range.label}",
            isFirst = true,
        )
        if (hasSteps) {
            RoundIconButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                label = "After",
                onClick = { model.onAction(StatsAction.Step(1)) },
                isFilled = false,
                isEnabled = model.canStepForward,
            )
        }
    }
    if (isOpen) {
        RangePanel(
            range = range,
            first = model.options?.first ?: model.today,
            today = model.today,
            onSelect = {
                isOpen = false
                model.onAction(StatsAction.SetRange(it))
            },
            onDismiss = { isOpen = false },
        )
    }
}

/** Opens a menu or panel, its label is what was chosen there. */
@Composable
internal fun FilterButton(
    label: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
    isEnabled: Boolean = true,
    isFirst: Boolean = false,
    hasMenu: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val color = if (isSelected) scheme.surface else scheme.onSurface
    Row(
        modifier = modifier
            .keepsFocus(isFirst)
            .focusShape(Corners.full)
            .background(if (isSelected) scheme.onSurface else scheme.surfaceContainerHighest)
            .clickable(role = Role.Button) { if (isEnabled) onClick() }
            .semantics {
                contentDescription = description
                if (!isEnabled) disabled()
            }.alpha(if (isEnabled) 1f else 0.5f)
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.m),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 220.dp),
        )
        if (hasMenu) Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
    }
}

/** A kind, or a library of the server. Null is everything. */
private class MediaChoice(
    /** A library can have the name of a kind or of another library. */
    val key: Any?,
    val label: String,
    val choose: (StatsFilter) -> StatsFilter,
    val isSelected: (StatsFilter) -> Boolean,
)

private fun StatsPageModel.kindChoices(): List<MediaChoice> {
    // A title only has one kind.
    if (place.titleId != null) return emptyList()
    val kinds = options?.kinds.orEmpty().map { kind ->
        MediaChoice(kind, kind.label, { it.copy(kind = kind, libraryId = null) }, { it.kind == kind && it.libraryId == null })
    }
    return if (kinds.size < 2) emptyList() else kinds
}

private fun StatsPageModel.libraryChoices(): List<MediaChoice> {
    val libraries = options?.libraries.orEmpty().filter { it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV }
    if (!isServer || place.titleId != null || libraries.size < 2) return emptyList()
    return libraries.map { library ->
        MediaChoice(library.id, library.name, { it.copy(kind = null, libraryId = library.id) }, { it.libraryId == library.id })
    }
}

private val allMedia = MediaChoice(
    key = null,
    label = StatsText.ALL_MEDIA,
    choose = { it.copy(kind = null, libraryId = null) },
    isSelected = { it.kind == null && it.libraryId == null },
)

/** Only what there is a choice of. */
private val StatsOptions?.deviceChoices: List<Pair<String?, String>>
    get() {
        val devices = this?.devices.orEmpty()
        return if (devices.size < 2) emptyList() else listOf(null to StatsText.ALL_DEVICES) + devices.map { it to it }
    }

@Composable
private fun AllFilters(model: StatsPageModel) {
    val filter = model.filter
    val kinds = model.kindChoices()
    val libraries = model.libraryChoices()

    fun action(choice: MediaChoice) =
        MenuAction(choice.label, isSelected = choice.isSelected(filter)) { model.onAction(StatsAction.SetFilter(choice.choose(filter))) }
    val media = listOf(allMedia) + kinds + libraries
    if (media.size > 1) {
        val selected = media.firstOrNull { it.isSelected(filter) } ?: allMedia
        MenuButton(
            label = selected.label,
            description = "Media: ${selected.label}",
            isSelected = selected !== allMedia,
            groups = listOf(
                MenuGroup((listOf(allMedia) + kinds).map(::action)),
                MenuGroup(libraries.map(::action), title = StatsText.LIBRARIES),
            ),
        )
    }
    val devices = model.options.deviceChoices
    if (devices.isNotEmpty()) {
        val label = filter.device ?: StatsText.ALL_DEVICES
        MenuButton(
            label = label,
            description = "Device: $label",
            isSelected = filter.device != null,
            groups = listOf(
                MenuGroup(
                    devices.map { (device, name) ->
                        MenuAction(name, isSelected = device == filter.device) {
                            model.onAction(StatsAction.SetFilter(filter.copy(device = device)))
                        }
                    },
                ),
            ),
        )
    }
    if (model.place.titleId == null && model.hasLongHistory) {
        val isComparing = filter.compares && model.canCompare
        FilterButton(
            label = StatsText.COMPARE,
            icon = Icons.AutoMirrored.Rounded.CompareArrows,
            onClick = { model.onAction(StatsAction.SetCompares(!filter.compares)) },
            description = "${model.compareText}, ${if (isComparing) "on" else "off"}",
            isSelected = isComparing,
            isEnabled = model.canCompare,
            hasMenu = false,
        )
    }
}

/** Like "Compare with 2024". */
private val StatsPageModel.compareText: String
    get() = filter.range.beforeText(today)?.let { "Compare with $it" } ?: StatsText.COMPARE_WITH_BEFORE

@Composable
internal fun MenuButton(
    label: String,
    description: String,
    isSelected: Boolean,
    groups: List<MenuGroup>,
    icon: ImageVector? = null,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Box {
        FilterButton(label, icon, onClick = { isOpen = true }, description = description, isSelected = isSelected)
        if (isOpen) ActionMenu(groups, onDismiss = { isOpen = false })
    }
}

/** Everything except the time, where a row has no place for it. */
@Composable
private fun FilterSheetButton(model: StatsPageModel) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val count = model.filter.chosenCount
    FilterButton(
        label = if (count > 0) "Filters · $count" else "Filters",
        icon = Icons.Rounded.Tune,
        onClick = { isOpen = true },
        description = if (count > 0) "Filters, $count active" else "Filters",
        isSelected = count > 0,
        hasMenu = false,
    )
    if (isOpen) Panel(onDismiss = { isOpen = false }, title = "Filters") { FilterRows(model) { isOpen = false } }
}

@Composable
private fun ColumnScope.FilterRows(
    model: StatsPageModel,
    onDone: () -> Unit,
) {
    val filter = model.filter
    ChoiceRow(
        label = "Measure",
        description = null,
        options = model.measures.map { it to it.label },
        selected = model.shownMeasure,
        isEnabled = true,
        onSelect = { model.onAction(StatsAction.SetMeasure(it)) },
        modifier = Modifier.takesFocus(),
    )
    val media = listOf(allMedia) + model.kindChoices() + model.libraryChoices()
    if (media.size > 1) {
        ChoiceRow(
            label = "Media",
            description = null,
            options = media.map { it.key to it.label },
            selected = media.firstOrNull { it.isSelected(filter) }?.key,
            isEnabled = true,
            onSelect = { key ->
                media.firstOrNull { it.key == key }?.let { model.onAction(StatsAction.SetFilter(it.choose(filter))) }
            },
        )
    }
    val devices = model.options.deviceChoices
    if (devices.isNotEmpty()) {
        ChoiceRow(
            label = "Device",
            description = null,
            options = devices,
            selected = filter.device,
            isEnabled = true,
            onSelect = { model.onAction(StatsAction.SetFilter(filter.copy(device = it))) },
        )
    }
    if (model.place.titleId == null && model.hasLongHistory) {
        ToggleRow(
            label = model.compareText,
            description = null,
            isChecked = filter.compares && model.canCompare,
            isEnabled = model.canCompare,
            onCheckedChange = { model.onAction(StatsAction.SetCompares(it)) },
        )
    }
    TextButton(onClick = onDone, modifier = Modifier.padding(horizontal = Space.s).heightIn(min = 48.dp)) { Text("Done") }
}

/** A sheet on phones, at the right on TVs and a dialog elsewhere. */
@Suppress("ktlint:compose:content-slot-reused")
@Composable
private fun Panel(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (windowSize == WindowSize.COMPACT || LocalKeyFocus.current.isTelevision) {
        BottomSheet(onDismiss, header = { SheetTitle(title) }) { content() }
        return
    }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .arrowKeys()
                .padding(Space.l)
                .widthIn(max = 640.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corners.large)
                .scrollsVertically()
                .padding(vertical = Space.m),
        ) {
            SheetTitle(title)
            content()
        }
    }
}

@Composable
private fun RangePanel(
    range: StatsRange,
    first: LocalDate,
    today: LocalDate,
    onSelect: (StatsRange) -> Unit,
    onDismiss: () -> Unit,
) {
    var isChoosingDates by rememberSaveable { mutableStateOf(false) }
    if (isChoosingDates) {
        DatesDialog(range, first, today, onSelect, onDismiss = { isChoosingDates = false })
        return
    }
    Panel("Time", onDismiss) {
        if (windowSize == WindowSize.COMPACT) {
            LastDays(range, onSelect)
            HorizontalDivider(Modifier.padding(vertical = Space.xs))
            Months(range, first, today, onSelect)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                LastDays(range, onSelect, Modifier.weight(0.8f))
                Months(range, first, today, onSelect, Modifier.weight(1f))
            }
        }
        // Writing dates with a remote control takes longer than the months above.
        if (!LocalKeyFocus.current.isTelevision) {
            MenuRow("Other dates", Icons.Rounded.CalendarMonth, onClick = { isChoosingDates = true })
        }
    }
}

@Composable
private fun LastDays(
    range: StatsRange,
    onSelect: (StatsRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    val choices = listOf(StatsRange.AllTime) + LAST_DAYS.map(StatsRange::Last)
    Column(modifier.selectableGroup()) {
        choices.forEach { choice ->
            MenuRow(
                label = choice.label,
                icon = null,
                onClick = { onSelect(choice) },
                isSelected = choice == range,
                modifier = Modifier.takesFocus(choice == (range.takeIf { it in choices } ?: StatsRange.AllTime)),
            )
        }
    }
}

/** One year at a time. */
@Composable
private fun Months(
    range: StatsRange,
    first: LocalDate,
    today: LocalDate,
    onSelect: (StatsRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = remember(range, today) { (range.days(today)?.endInclusive?.year ?: today.year).coerceIn(first.year, today.year) }
    var year by rememberSaveable(range.toString()) { mutableIntStateOf(shown) }
    Column(modifier.padding(horizontal = Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                label = "Year before",
                onClick = { year -= 1 },
                isFilled = false,
                isEnabled = year > first.year,
            )
            PanelChoice(
                label = "All of $year",
                description = "All of $year",
                isSelected = range == StatsRange.Year(year),
                isEnabled = true,
                onClick = { onSelect(StatsRange.Year(year)) },
                modifier = Modifier.weight(1f),
            )
            RoundIconButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                label = "Next year",
                onClick = { year += 1 },
                isFilled = false,
                isEnabled = year < today.year,
            )
        }
        (1..12).chunked(3).forEach { months ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                months.forEach { number ->
                    val month = StatsRange.Month(year, number)
                    val days = month.days(today)
                    PanelChoice(
                        label = month.pathLabel.take(3),
                        description = month.label,
                        isSelected = range == month,
                        isEnabled = days != null && days.start <= today && days.endInclusive >= first,
                        onClick = { onSelect(month) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelChoice(
    label: String,
    description: String,
    isSelected: Boolean,
    isEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .focusShape(Corners.small)
            .background(if (isSelected) scheme.onSurface else Color.Transparent)
            .selectable(isSelected, role = Role.RadioButton) { if (isEnabled) onClick() }
            .semantics {
                contentDescription = description
                if (!isEnabled) disabled()
            }.alpha(if (isEnabled) 1f else 0.35f)
            .heightIn(min = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = if (isSelected) scheme.surface else scheme.onSurface)
    }
}

/** The calendar works with the start of days in UTC. */
private fun LocalDate.toPickerMillis(): Long = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

private fun Long.toPickedDate(): LocalDate = Instant.fromEpochMilliseconds(this).toLocalDateTime(TimeZone.UTC).date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatesDialog(
    range: StatsRange,
    first: LocalDate,
    today: LocalDate,
    onSelect: (StatsRange) -> Unit,
    onDismiss: () -> Unit,
) {
    val days = range.days(today)
    val last = today.toPickerMillis()
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = days?.start?.let { maxOf(it, first).toPickerMillis() },
        initialSelectedEndDateMillis = days?.endInclusive?.let { minOf(it, today).toPickerMillis() },
        initialDisplayedMonthMillis = (days?.endInclusive?.let { minOf(it, today) } ?: today).toPickerMillis(),
        yearRange = first.year..today.year,
        selectableDates = remember(first, last) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis in first.toPickerMillis()..last
            }
        },
    )
    val from = state.selectedStartDateMillis?.toPickedDate()
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    // One day is enough.
                    if (from != null) onSelect(StatsRange.of(from, state.selectedEndDateMillis?.toPickedDate() ?: from))
                },
                enabled = from != null,
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) {
        DateRangePicker(state, modifier = Modifier.weight(1f).padding(top = Space.m))
    }
}

/** What was pressed in charts, and the way back up from the time that is shown. */
@Composable
internal fun PathAndChips(
    model: StatsPageModel,
    modifier: Modifier = Modifier,
) {
    val path = model.filter.range.path()
    if (path.size == 1 && model.chips.isEmpty()) return
    Column(modifier) {
        if (model.chips.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                model.chips.forEach { chip -> RemovableChip(chip.label) { model.onAction(StatsAction.RemoveChip(chip.kind)) } }
                if (model.chips.size > 1) {
                    ChoiceChip(StatsText.CLEAR_ALL, isSelected = false, onClick = { model.onAction(StatsAction.ClearChips) })
                }
            }
        }
        if (path.size > 1) {
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                path.dropLast(1).forEach { range ->
                    Text(
                        text = range.pathLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .keepsFocus()
                            .focusShape(Corners.small)
                            .clickable(role = Role.Button) { model.onAction(StatsAction.SetRange(range)) }
                            .heightIn(min = 48.dp)
                            .widthIn(min = 48.dp)
                            .padding(horizontal = Space.xs, vertical = 14.dp),
                    )
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = path.last().pathLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = Space.xs),
                )
            }
        }
    }
}
