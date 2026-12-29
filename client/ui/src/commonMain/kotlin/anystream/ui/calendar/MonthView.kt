/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarView
import anystream.presentation.calendar.label
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.calendar.toWeekLabel
import anystream.presentation.calendar.week
import anystream.presentation.calendar.weeks
import anystream.ui.components.BottomSheet
import anystream.ui.components.SheetTitle
import anystream.ui.components.UpdatingBar
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus
import kotlinx.datetime.LocalDate
import kotlinx.datetime.yearMonth

internal const val EMPTY_MONTH = "Nothing comes out this month."
private const val EMPTY_DAY = "Nothing comes out on this day."

/** Of the days with marks, also for a finger. */
private val DOTS_HEIGHT = 52.dp

/** So high that a release fits below the number, and not higher than what is easy to look over. */
private val RELEASES_HEIGHT = 92.dp..180.dp
private val RELEASES_GAP = 4.dp

internal val CalendarScreenModel.isMonthLoading: Boolean get() = !monthState.isLoaded && !monthState.hasFailed

/** The days of a month or week, with the releases of the selected one below them. */
@Composable
internal fun StackedView(
    model: CalendarScreenModel,
    view: CalendarView,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val state = rememberLazyListState()
    val isWeek = view == CalendarView.WEEK
    val week = model.selected.week(model.firstDayOfWeek)
    // What is inside of it has the margin of a phone.
    val width = Modifier.fillMaxWidth().padding(start = screenMargin - Space.m, end = screenEndMargin - Space.m)
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        item(key = "new") { NewEpisodesRow(model.newEpisodes, onMediaClick) }
        item(key = "days") {
            val onMove = if (isWeek) model.onMoveWeeks else model.onMoveMonths
            Column(width) {
                PeriodBar(
                    label = if (isWeek) week.toWeekLabel() else model.month.label,
                    name = if (isWeek) "week" else "month",
                    model = model,
                    onMove = onMove,
                    modifier = Modifier.padding(start = Space.m, end = Space.xxs),
                )
                UpdatingBar(model.isMonthLoading, "Loading")
                Column(Modifier.pages(if (isWeek) week.first() else model.month.firstDay, onMove).padding(horizontal = Space.xs)) {
                    WeekdayNames(model)
                    DayGrid(
                        model = model,
                        weeks = if (isWeek) {
                            listOf(
                                week,
                            )
                        } else {
                            remember(model.month, model.firstDayOfWeek) { model.month.weeks(model.firstDayOfWeek) }
                        },
                        cellHeight = DOTS_HEIGHT,
                        leadsOn = false,
                    ) { day -> DotsCell(model, day, isInPeriod = isWeek || day.yearMonth == model.month) }
                }
            }
        }
        item(key = "day") {
            DayName(
                text = model.selected.toCalendarDay(model.today),
                modifier = width.padding(start = Space.m, end = Space.m, top = Space.s, bottom = Space.xxs),
            )
        }
        dayItems(model, onMediaClick, width)
    }
}

/** The releases of the selected day, or why there are none. */
private fun LazyListScope.dayItems(
    model: CalendarScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = model.selectedItems
    if (items.isEmpty()) {
        item(key = "message") {
            when {
                model.monthState.hasFailed || model.isMonthEmpty -> CalendarMessage(model, EMPTY_MONTH, model.monthState.nextDate, modifier)
                model.isMonthLoading -> SettingsMessage("Loading…", modifier)
                else -> SettingsMessage(EMPTY_DAY, modifier)
            }
        }
    }
    items(items, key = { it.key }, contentType = { "item" }) { item ->
        CalendarRow(item, onClick = { onMediaClick(item.opens) }, modifier = modifier.padding(horizontal = Space.xs))
    }
}

/** A month beside its selected day. A remote control goes from a day to its releases with OK, and back with Back. */
@Composable
internal fun BesideView(
    model: CalendarScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val keyFocus = LocalKeyFocus.current
    val days = remember { DayFocus() }
    val releases = remember { FocusRequester() }
    var isInReleases by remember { mutableStateOf(false) }
    BackHandler(enabled = isInReleases && keyFocus.isShown) { days.request(model.selected) }
    Row(Modifier.fillMaxSize().padding(start = screenMargin, end = screenEndMargin)) {
        Column(Modifier.weight(1.1f).fillMaxHeight()) {
            PeriodBar(model.month.label, "month", model, model.onMoveMonths)
            UpdatingBar(model.isMonthLoading, "Loading")
            WeekdayNames(model)
            BoxWithConstraints(Modifier.weight(1f).pages(model.month, model.onMoveMonths)) {
                val weeks = remember(model.month, model.firstDayOfWeek) { model.month.weeks(model.firstDayOfWeek) }
                val height = ((maxHeight - navigationBarHeight()) / weeks.size).coerceIn(48.dp, 68.dp)
                Box(Modifier.fillMaxSize().scrollsVertically()) {
                    DayGrid(
                        model = model,
                        weeks = weeks,
                        cellHeight = height,
                        leadsOn = true,
                        focus = days,
                        onOpen = {
                            if (keyFocus.isShown && it == model.selected &&
                                model.selectedItems.isNotEmpty()
                            ) {
                                releases.requestFocus()
                            }
                        },
                        modifier = Modifier.padding(bottom = navigationBarHeight()),
                    ) { day -> DotsCell(model, day, isInPeriod = day.yearMonth == model.month) }
                }
            }
        }
        val state = rememberLazyListState()
        LaunchedEffect(model.selected) { state.scrollToItem(0) }
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = Space.l)) {
            DayName(model.selected.toCalendarDay(model.today), Modifier.padding(horizontal = Space.xs, vertical = Space.s))
            LazyColumn(
                state = state,
                modifier = Modifier
                    .onFocusChanged { isInReleases = it.hasFocus }
                    .focusRequester(releases)
                    .focusGroup()
                    .fillMaxSize()
                    .fadesAtEnds(state)
                    .scrollsToEnds(state),
                contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
            ) { dayItems(model, onMediaClick) }
        }
    }
}

/** A month whose days show their releases. A day opens with all of them. */
@Composable
internal fun WideMonthView(
    model: CalendarScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        NewEpisodesRow(model.newEpisodes, onMediaClick)
        Column(Modifier.weight(1f).padding(start = screenMargin, end = screenEndMargin)) {
            PeriodBar(model.month.label, "month", model, model.onMoveMonths)
            UpdatingBar(model.isMonthLoading, "Loading")
            WeekdayNames(model, gap = RELEASES_GAP, textAlign = TextAlign.Start)
            BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                val weeks = remember(model.month, model.firstDayOfWeek) { model.month.weeks(model.firstDayOfWeek) }
                val bottom = Space.m + navigationBarHeight()
                val height = ((maxHeight - bottom) / weeks.size - RELEASES_GAP).coerceIn(RELEASES_HEIGHT)
                Box(Modifier.fillMaxSize().pages(model.month, model.onMoveMonths).scrollsVertically()) {
                    DayGrid(
                        model = model,
                        weeks = weeks,
                        cellHeight = height,
                        leadsOn = true,
                        gap = RELEASES_GAP,
                        onOpen = { day -> if (model.days[day] != null) opened = day.toString() },
                        modifier = Modifier.padding(bottom = bottom),
                    ) { day -> ReleasesCell(model, day, height) }
                }
                if (model.isMonthEmpty || model.monthState.hasFailed) {
                    CalendarMessage(
                        model = model,
                        text = EMPTY_MONTH,
                        nextDate = model.monthState.nextDate,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .widthIn(max = 320.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest, Corners.medium)
                            .padding(Space.xs),
                    )
                }
            }
        }
    }
    opened?.let(LocalDate::parse)?.let { day ->
        DaySheet(model, day, onDismiss = { opened = null }) {
            opened = null
            onMediaClick(it)
        }
    }
}

@Composable
private fun DaySheet(
    model: CalendarScreenModel,
    day: LocalDate,
    onDismiss: () -> Unit,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    BottomSheet(onDismiss, header = { SheetTitle(day.toCalendarDay(model.today)) }) {
        model.days[day].orEmpty().forEachIndexed { index, item ->
            CalendarRow(
                item = item,
                onClick = { onMediaClick(item.opens) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.m).takesFocus(index == 0),
            )
        }
    }
}
