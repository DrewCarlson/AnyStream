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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.calendar.CalendarDay
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarScreenModel
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.profile.LoadingList
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.keepsFocus
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import kotlinx.datetime.LocalDate

private const val EARLIER_LABEL = "Earlier"
private const val EMPTY_TEXT = "Nothing is coming up."

/** Of the names of the days beside their releases. */
private val DAY_WIDTH = 132.dp

/** The days with releases, one after the other. */
@Composable
internal fun AgendaView(
    model: CalendarScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val agenda = model.agenda
    val days = agenda.days
    when {
        days == null && agenda.hasFailed -> {
            ErrorState(LOADING_FAILED, model.onRetry)
        }

        days == null -> {
            LoadingList()
        }

        days.isEmpty() -> {
            Column(Modifier.fillMaxSize()) {
                NewEpisodesRow(model.newEpisodes, onMediaClick)
                when {
                    model.isFiltered -> {
                        EmptyState(EMPTY_TEXT, Icons.Rounded.CalendarMonth, Modifier, "Clear filters", model::clearFilter)
                    }

                    agenda.hasEarlier -> {
                        EmptyState(EMPTY_TEXT, Icons.Rounded.CalendarMonth, Modifier, EARLIER_LABEL, model.onLoadEarlier)
                    }

                    else -> {
                        EmptyState(EMPTY_TEXT, Icons.Rounded.CalendarMonth)
                    }
                }
            }
        }

        else -> {
            AgendaList(model, days, onMediaClick)
        }
    }
}

private class AgendaEntry(
    val day: CalendarDay,
    val item: CalendarItem,
) {
    val isFirstOfDay: Boolean get() = item === day.items.first()
}

@Composable
private fun AgendaList(
    model: CalendarScreenModel,
    days: List<CalendarDay>,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val agenda = model.agenda
    val state = rememberLazyListState()
    val hasDaysBeside = windowSize != WindowSize.COMPACT
    val hasNew = model.newEpisodes.newShows().isNotEmpty()

    /** The first day when the earlier ones were asked for, which are added above it. */
    var firstBefore by remember { mutableStateOf<LocalDate?>(null) }
    var focusedKey by remember { mutableStateOf<String?>(null) }
    val before = firstBefore
    val lastEarlier = if (before == null) null else days.lastOrNull { it.date < before }
    if (lastEarlier != null) {
        // The button that was pressed is at the top, so the list would show the very first of the new days.
        SideEffect {
            val rows = days.takeWhile { it !== lastEarlier }.sumOf { it.items.size + if (hasDaysBeside) 0 else 1 }
            state.requestScrollToItem(rows + listOf(hasNew, agenda.hasEarlier).count { it })
            focusedKey = lastEarlier.items.last().key
            firstBefore = null
        }
    }
    val firstKey = remember(days, model.today) {
        (days.firstOrNull { it.date >= model.today } ?: days.last()).items.first().key
    }
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().fadesAtEnds(state).scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        if (hasNew) item(key = "new") { NewEpisodesRow(model.newEpisodes, onMediaClick, isFirst = true) }
        if (agenda.hasEarlier) {
            item(key = "earlier") {
                if (before != null && agenda.hasFailed) {
                    RetryMessage(LOADING_FAILED, model.onRetry, Modifier.agendaRow(hasDaysBeside))
                } else {
                    TextButton(
                        onClick = {
                            if (firstBefore == null && !agenda.isLoading) {
                                firstBefore = days.first().date
                                model.onLoadEarlier()
                            }
                        },
                        modifier = Modifier.agendaRow(hasDaysBeside).keepsFocus(),
                    ) { Text(if (before == null) EARLIER_LABEL else "Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        days.forEach { day ->
            if (!hasDaysBeside) {
                item(key = day.date.toString(), contentType = "day") {
                    DayName(day.label, Modifier.padding(start = Space.m, end = Space.m, top = Space.m, bottom = Space.xxs))
                }
            }
            items(day.items.map { AgendaEntry(day, it) }, key = { it.item.key }, contentType = { "item" }) { entry ->
                val item = entry.item
                val row: @Composable (Modifier) -> Unit = { modifier ->
                    CalendarRow(
                        item = item,
                        onClick = { onMediaClick(item.opens) },
                        isFirst = !hasNew && item.key == firstKey,
                        modifier = modifier.takesFocus(item.key == focusedKey),
                    )
                }
                if (hasDaysBeside) {
                    Row(Modifier.padding(start = screenMargin, end = screenEndMargin, top = if (entry.isFirstOfDay) Space.s else 0.dp)) {
                        DayName(
                            text = day.label,
                            // The others only keep its place.
                            modifier = Modifier.width(DAY_WIDTH).padding(top = Space.s).then(
                                if (entry.isFirstOfDay) Modifier else Modifier.clearAndSetSemantics {},
                            ),
                            isShown = entry.isFirstOfDay,
                        )
                        row(Modifier.widthIn(max = 720.dp))
                    }
                } else {
                    row(Modifier.padding(horizontal = Space.xs))
                }
            }
        }
        if (agenda.hasFailed && before == null) {
            item(key = "failed") { RetryMessage(LOADING_FAILED, model.onRetry, Modifier.agendaRow(hasDaysBeside)) }
        } else if (agenda.hasLater) {
            item(key = "later") {
                val currentOnLoadLater by rememberUpdatedState(model.onLoadLater)
                LaunchedEffect(days.size, agenda.isLoading) { if (!agenda.isLoading) currentOnLoadLater() }
                SettingsMessage("Loading…", Modifier.agendaRow(hasDaysBeside))
            }
        }
    }
}

/** Starts where the releases do. */
@Composable
private fun Modifier.agendaRow(hasDaysBeside: Boolean): Modifier =
    if (hasDaysBeside) padding(start = screenMargin + DAY_WIDTH - Space.xs) else padding(horizontal = Space.xxs)

@Composable
internal fun DayName(
    text: String,
    modifier: Modifier = Modifier,
    isShown: Boolean = true,
) {
    Text(
        text = if (isShown) text else "",
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier.fillMaxWidth().semantics { if (isShown) heading() },
    )
}
