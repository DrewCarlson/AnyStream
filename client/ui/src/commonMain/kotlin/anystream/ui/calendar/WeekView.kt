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

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Badge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.shortLabel
import anystream.presentation.calendar.toSpokenDay
import anystream.presentation.calendar.toWeekLabel
import anystream.presentation.calendar.week
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.UpdatingBar
import anystream.ui.components.cardClickable
import anystream.ui.components.pressScale
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusHighlight
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsVertically
import anystream.ui.util.windowSize
import kotlinx.datetime.LocalDate

private const val EMPTY_WEEK = "Nothing comes out this week."

/** A week with the posters of each day below it. */
@Composable
internal fun WeekView(
    model: CalendarScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val week = model.selected.week(model.firstDayOfWeek)
    val isTelevision = LocalKeyFocus.current.isTelevision
    val gap = windowSize.cardSpacing
    val scroll = rememberScrollState()
    LaunchedEffect(week.first()) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxSize()) {
        // Without it, the posters would be out of sight on a TV.
        if (!isTelevision) NewEpisodesRow(model.newEpisodes, onMediaClick)
        Column(Modifier.weight(1f).padding(start = screenMargin, end = screenEndMargin)) {
            PeriodBar(week.toWeekLabel(), "week", model, model.onMoveWeeks)
            UpdatingBar(model.isMonthLoading, "Loading")
            Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(gap)) {
                week.forEach { day -> DayColumnName(model, day, Modifier.weight(1f)) }
            }
            if (week.all { model.days[it] == null } && !model.isMonthLoading) {
                val next = model.days.keys
                    .filter { it > week.last() }
                    .minOrNull() ?: model.monthState.nextDate
                CalendarMessage(model, EMPTY_WEEK, next, isFirst = true)
                return@Column
            }
            val firstDay = week.firstOrNull { it >= model.selected && it in model.days } ?: week.firstOrNull { it in model.days }
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .pages(week.first(), model.onMoveWeeks)
                    .fadesAtEnds(scroll)
                    .scrollsVertically(scroll)
                    .padding(top = Space.xs, bottom = Space.l + navigationBarHeight()),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                week.forEach { day ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                        model.days[day].orEmpty().forEachIndexed { index, item ->
                            key(
                                item.key,
                            ) { WeekCard(item, onClick = { onMediaClick(item.opens) }, isFirst = day == firstDay && index == 0) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayColumnName(
    model: CalendarScreenModel,
    day: LocalDate,
    modifier: Modifier = Modifier,
) {
    val spoken = day.toSpokenDay(model.days[day].orEmpty().size)
    Row(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = spoken
            heading()
        },
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(day.dayOfWeek.shortLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DayNumber(day, isToday = day == model.today, isSelected = false)
    }
}

@Composable
private fun WeekCard(
    item: CalendarItem,
    onClick: () -> Unit,
    isFirst: Boolean,
) {
    val interactions = remember { MutableInteractionSource() }
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(POSTER_ASPECT_RATIO)
                .focusHighlight(isFirst)
                .pressScale(interactions, Corners.small)
                .cardClickable(
                    title = item.title,
                    subtitle = item.details,
                    onClick = onClick,
                    onClickLabel = "Open details",
                    onMenuClick = null,
                    description = listOfNotNull("New".takeIf { item.isNew }, item.tag, item.status).joinToString("\n"),
                    interactions = interactions,
                ),
        ) {
            ItemPoster(item.posterId, Modifier.fillMaxSize(), item.title)
            if (item.isNew) {
                Badge(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                ) { Text("New") }
            }
        }
        // The card tells it to screen readers.
        Column(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy(2.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = item.details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            item.shownStatus?.let { StatusText(item.state, it) }
        }
    }
}
