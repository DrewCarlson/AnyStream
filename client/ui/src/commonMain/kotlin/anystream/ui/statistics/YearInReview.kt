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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EventBusy
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import anystream.models.api.StatsReview
import anystream.models.api.StatsTitleRow
import anystream.presentation.statistics.ChartTip
import anystream.presentation.statistics.ReviewFact
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsFilter
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.calendarCells
import anystream.presentation.statistics.calendarTable
import anystream.presentation.statistics.comparisonText
import anystream.presentation.statistics.facts
import anystream.presentation.statistics.genreBars
import anystream.presentation.statistics.genreTitle
import anystream.presentation.statistics.hoursText
import anystream.presentation.statistics.introduction
import anystream.presentation.statistics.monthBars
import anystream.presentation.statistics.monthText
import anystream.presentation.statistics.monthTitle
import anystream.presentation.statistics.titlesHeading
import anystream.presentation.statistics.toAmount
import anystream.ui.components.EmptyState
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.WindowSize
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.windowSize
import kotlinx.datetime.number

/** The best of a year. Parts without anything in them are left out. */
internal fun LazyListScope.reviewItems(
    model: StatsPageModel,
    content: StatsContent.Review,
) {
    val review = content.review
    if (review.total.plays == 0) {
        item(key = "nothing") { EmptyState("Nothing was played in ${review.year}.", Icons.Rounded.EventBusy) }
        return
    }
    val inYear = StatsFilter(range = StatsRange.Year(review.year))
    card(model, "hours") { HoursOfYear(review) }
    val monthTitle = review.monthTitle
    card(model, "best") {
        CardRow(
            first = if (review.top.isEmpty()) null else ({ TitlesOfYear(review, model.onAction, it) }),
            second = if (monthTitle == null) null else ({ MonthsOfYear(monthTitle, review, model.onAction, it) }),
        )
    }
    val genreTitle = review.genreTitle
    val facts = review.facts()
    if (genreTitle != null || facts.isNotEmpty()) {
        card(model, "facts") {
            CardRow(
                first = if (genreTitle == null) {
                    null
                } else {
                    { modifier ->
                        val bars = remember(review) { review.genreBars() }
                        StatsCard(genreTitle, modifier) {
                            BarList(
                                rows = bars,
                                onOpen = { model.onAction(StatsAction.OpenTitles(inYear.copy(genre = it))) },
                            )
                        }
                    }
                },
                second = if (facts.isEmpty()) null else ({ FactsOfYear(facts, model.onAction, it) }),
            )
        }
    }
    if (review.calendar.isNotEmpty()) {
        card(model, "calendar") {
            val cells = remember(review) { review.calendarCells(model.today) }
            val title = "Every day of ${review.year}"
            StatsCard(title, table = { cells.calendarTable() }) {
                CalendarView(title, cells, onOpen = { model.onAction(StatsAction.OpenRange(StatsRange.Day(it))) })
                AmountLegend()
            }
        }
    }
}

@Composable
private fun HoursOfYear(review: StatsReview) {
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val glow = Brush.horizontalGradient(listOf(colors.primary.copy(alpha = 0.3f), colors.primary.copy(alpha = 0.04f)))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .scrollsWithKeys()
            .background(surface, Corners.large)
            .background(glow, Corners.large)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Space.l, vertical = if (hasCompactCharts) Space.l else 36.dp),
    ) {
        Text(review.introduction, style = MaterialTheme.typography.titleMedium)
        Text(
            text = review.hoursText,
            style = if (windowSize == WindowSize.COMPACT) MaterialTheme.typography.displayMedium else MaterialTheme.typography.displayLarge,
            modifier = Modifier.semantics { heading() },
        )
        review.comparisonText?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TitlesOfYear(
    review: StatsReview,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    StatsCard(review.titlesHeading.orEmpty(), modifier) {
        review.top.forEachIndexed { index, title -> TitleOfYear(title, isFirst = index == 0, onAction) }
    }
}

@Composable
private fun TitleOfYear(
    title: StatsTitleRow,
    isFirst: Boolean,
    onAction: (StatsAction) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button) { onAction(StatsAction.OpenTitle(title.id)) }
            .heightIn(min = 48.dp)
            .padding(Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatsPoster(title.id, title.kind, title.exists, width = if (isFirst) 88.dp else 32.dp)
        Column(Modifier.weight(1f)) {
            Text(
                text = title.title,
                style = if (isFirst) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge,
                maxLines = if (isFirst) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = title.amount.time.toAmount(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MonthsOfYear(
    title: String,
    review: StatsReview,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bars = remember(review) { review.monthBars() }
    StatsCard(title, modifier) {
        review.monthText?.let { Hint(it, Modifier.padding(bottom = Space.m)) }

        fun Density.slotOf(
            index: Int,
            size: Size,
        ): Rect {
            val width = size.width / bars.size
            return Rect(width * index, 0f, width * (index + 1), size.height)
        }
        val best = bars.indices.maxByOrNull { bars[it].size } ?: 0
        val parts = ChartParts(
            count = bars.size,
            initial = best,
            tipOf = { index -> bars[index].run { ChartTip(value, label, spoken = "$label, $value") } },
            boundsOf = { index, size -> slotOf(index, size) },
            next = { index, direction -> nextInRow(index, bars.size, direction) },
            onOpen = { onAction(StatsAction.OpenRange(StatsRange.Month(review.year, bars[it].key))) },
            isUsed = { bars[it].key <= review.to.month.number },
            tipTopOf = { index, size -> size.height * (1 - bars[index].size) },
        )
        ChartPad(title, parts, height = 140.dp) { marked, _ ->
            bars.forEachIndexed { index, bar ->
                val slot = slotOf(index, size)
                if (index == marked) drawRect(StatsColors.marked, slot.topLeft, slot.size)
                val height = if (bar.size > 0) (size.height * bar.size).coerceAtLeast(2.dp.toPx()) else 0f
                val width = minOf(24.dp.toPx(), slot.width - 2.dp.toPx())
                drawRoundRect(
                    color = if (index == best) StatsColors.shows else StatsColors.muted,
                    topLeft = slot.bottomCenter.copy(x = slot.center.x - width / 2, y = slot.bottom - height),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            bars.forEach { bar ->
                Text(
                    text = bar.label.take(1),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).clearAndSetSemantics {},
                )
            }
        }
    }
}

@Composable
private fun FactsOfYear(
    facts: List<ReviewFact>,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, Corners.medium)
            .padding(Space.xs),
    ) {
        facts.forEach { fact ->
            val action = fact.action
            val pressable = if (action == null) {
                Modifier.scrollsWithKeys().semantics(mergeDescendants = true) {}
            } else {
                Modifier
                    .keepsFocus()
                    .focusShape(Corners.small)
                    .clickable(role = Role.Button) { onAction(action) }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(pressable)
                    .heightIn(min = 48.dp)
                    .padding(Space.xs),
            ) {
                Text(fact.title, style = MaterialTheme.typography.titleMedium)
                Text(fact.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
