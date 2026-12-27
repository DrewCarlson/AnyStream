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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTitleSort
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.about
import anystream.presentation.statistics.columnChart
import anystream.presentation.statistics.counted
import anystream.presentation.statistics.facts
import anystream.presentation.statistics.finishedText
import anystream.presentation.statistics.label
import anystream.presentation.statistics.table
import anystream.presentation.statistics.text
import anystream.presentation.statistics.titleReset
import anystream.presentation.statistics.toBars
import anystream.presentation.statistics.valueText
import anystream.ui.components.Avatar
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.PrimaryButton
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.windowSize

/** Everything that was played in the period, as posters. */
internal fun LazyListScope.titlesItems(
    model: StatsPageModel,
    content: StatsContent.Titles,
    layout: StatsLayout,
) {
    val filter = content.place.filter
    if (content.genres.isNotEmpty()) card(model, "genres") { GenreChips(content.genres, model) }
    if (content.titles.isEmpty() && content.place.sort == StatsTitleSort.MOST) {
        nothingItem(model)
        return
    }
    card(model, "order") {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CountText(content.count.counted("title"))
            SortChoice(model)
        }
    }
    if (content.titles.isEmpty()) {
        card(model, "none") {
            val isAgain = content.place.sort == StatsTitleSort.AGAIN
            Hint(if (isAgain) "Nothing was watched to the end more than once." else "Everything you started in this time was finished.")
        }
    }
    content.titles.chunked(layout.posterColumns).forEach { row ->
        card(model, "titles ${row.first().id.value}", contentType = "titles") {
            Row(horizontalArrangement = Arrangement.spacedBy(windowSize.cardSpacing)) {
                row.forEach { title ->
                    val value = title.valueText(content.place.sort, filter.measure, model.today)
                    TitleCard(title, value, model.onAction, Modifier.weight(1f))
                }
                repeat(layout.posterColumns - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
    moreItem(model, content.paging)
}

@Composable
private fun GenreChips(
    genres: List<String>,
    model: StatsPageModel,
) {
    val filter = model.filter
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        genres.forEach { genre ->
            val isSelected = genre == filter.genre
            ChoiceChip(
                label = genre,
                isSelected = isSelected,
                onClick = { model.onAction(StatsAction.SetFilter(filter.copy(genre = genre.takeUnless { isSelected }))) },
                modifier = Modifier.keepsFocus(),
            )
        }
    }
}

@Composable
private fun SortChoice(model: StatsPageModel) {
    val selected = model.place.sort
    if (windowSize >= WindowSize.EXPANDED) {
        SegmentChoice(
            label = "Order",
            options = StatsTitleSort.entries.map { it to it.label },
            selected = selected,
            onSelect = { model.onAction(StatsAction.SetSort(it)) },
        )
    } else {
        val actions = StatsTitleSort.entries.map { sort ->
            MenuAction(sort.label, isSelected = sort == selected) { model.onAction(StatsAction.SetSort(sort)) }
        }
        MenuButton(selected.label, description = "Order: ${selected.label}", isSelected = false, groups = listOf(MenuGroup(actions)))
    }
}

@Composable
private fun TitleCard(
    title: StatsTitleRow,
    value: String,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button) { onAction(StatsAction.OpenTitle(title.id)) }
            .padding(Space.xxs),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        StatsPoster(title.id, title.kind, title.exists, width = null, modifier = Modifier.padding(bottom = Space.xxs))
        Text(title.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What a title is and how much of the whole history belongs to it, above the filters. */
@Composable
internal fun TitleHeader(
    title: StatsTitle,
    model: StatsPageModel,
) {
    val row = title.title
    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        StatsPoster(row.id, row.kind, row.exists, width = if (windowSize == WindowSize.COMPACT) 88.dp else 112.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = row.about(title.genres),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.l),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) { remember(title) { title.facts() }.forEach { FigureItem(it) } }
            if (row.exists) {
                PrimaryButton(
                    text = StatsText.OPEN_TITLE,
                    onClick = { model.onAction(StatsAction.LeaveToTitle(row.id)) },
                    modifier = Modifier.keepsFocus(),
                )
            }
        }
    }
}

internal fun LazyListScope.titleItems(
    model: StatsPageModel,
    content: StatsContent.Title,
) {
    val title = content.title
    val range = content.place.filter.range
    val measure = content.place.filter.measure
        .takeIf { it != StatsMeasure.TITLES } ?: StatsMeasure.PLAYS
    if (title.total.plays == 0) {
        card(model, "never") {
            Column {
                Hint("Not played in this time.")
                val (label, reset) = model.titleReset
                TextButton(onClick = { model.onAction(reset) }, modifier = Modifier.keepsFocus().heightIn(min = 48.dp)) { Text(label) }
            }
        }
    } else if (title.buckets.isNotEmpty() && range !is StatsRange.Day) {
        card(model, "time") {
            val isCompact = hasCompactCharts
            val chart = remember(title, measure, isCompact) { title.columnChart(measure, isCompact, model.today, range) }
            val name = if (measure == StatsMeasure.TIME) "Time played" else measure.label
            StatsCard(name, detail = title.total.text(measure), table = { chart.table(measure, title.unit) }) {
                ColumnsView(
                    name = name,
                    chart = chart.copy(kinds = emptyList()),
                    today = model.today,
                    onOpen = { model.onAction(StatsAction.OpenRange(it)) },
                    onSelect = { model.onAction(StatsAction.OpenRange(it)) },
                    height = 160.dp,
                )
            }
        }
    }
    if (title.seasons.any { it.episodes.isNotEmpty() }) card(model, "episodes") { EpisodesCard(title) }
    if (title.users.size > 1) {
        card(model, "users") {
            val bars = remember(title, measure) { title.users.toBars(measure, { it.user }, { it.user.displayName }, { it.amount }) }
            StatsCard(StatsText.WHO_WATCHED, table = { bars.table("Person", measure) }) {
                BarList(bars, onOpen = { model.onAction(StatsAction.OpenUser(it)) }, leading = { Avatar(it, 28.dp) })
            }
        }
    }
    if (content.history.plays.isNotEmpty()) {
        card(model, "history") { StatsCard("History") { DaysOfTitle(content.history, model) } }
        moreItem(model, content.history.paging)
    }
}

/** Shows at once what is still to be watched. */
@Composable
private fun EpisodesCard(title: StatsTitle) {
    val squareSize = if (windowSize == WindowSize.COMPACT) 40.dp else 32.dp
    StatsCard(StatsText.EPISODES) {
        title.seasons.filter { it.episodes.isNotEmpty() }.forEach { season ->
            Text(
                text = if (season.season == 0) "Specials" else "Season ${season.season}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = Space.xxs),
            )
            EpisodeSquares(season, squareSize, Modifier.padding(bottom = Space.xs))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            listOf(finishedText(0), "Once", "Twice", "More often").forEachIndexed { times, label ->
                LegendItem(label, StatsColors.ofTimes(times))
            }
        }
    }
}
