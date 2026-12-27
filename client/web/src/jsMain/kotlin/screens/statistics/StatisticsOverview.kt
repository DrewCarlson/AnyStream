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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.components.activity.BiIcon
import anystream.models.api.StatsAmount
import anystream.models.api.StatsHighlights
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsOverview
import anystream.models.api.StatsTop
import anystream.presentation.statistics.HighlightIcon
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.calendarCells
import anystream.presentation.statistics.calendarTable
import anystream.presentation.statistics.columnChart
import anystream.presentation.statistics.difference
import anystream.presentation.statistics.figures
import anystream.presentation.statistics.genreBars
import anystream.presentation.statistics.headline
import anystream.presentation.statistics.heatCells
import anystream.presentation.statistics.hoursTable
import anystream.presentation.statistics.hoursText
import anystream.presentation.statistics.hoursTitle
import anystream.presentation.statistics.importedText
import anystream.presentation.statistics.items
import anystream.presentation.statistics.label
import anystream.presentation.statistics.stripPoints
import anystream.presentation.statistics.table
import anystream.presentation.statistics.text
import anystream.presentation.statistics.timeline
import anystream.presentation.statistics.toDays
import anystream.presentation.statistics.value
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Duration

private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/** With less there is no pattern to see. */
private const val FEWEST_HIGHLIGHTS = 2

@Composable
internal fun StatsOverviewPage(
    model: StatsPageModel,
    content: StatsContent.Overview,
    isNarrow: Boolean,
) {
    val overview = content.overview
    val range = content.place.filter.range
    if (overview.total == StatsAmount()) {
        NothingFits(model)
        return
    }
    Div({ classes("as-stats-cards") }) {
        AmountCard(model, content, isNarrow)
        if (range is StatsRange.Day) {
            StatsCard("plays", StatsText.PLAYED_ON_THIS_DAY, isWide = true) {
                StatsPlayList(overview.plays, showsUsers(model)) { model.onAction(StatsAction.OpenPlay(it)) }
            }
            return@Div
        }
        val hasHours = overview.hours.any { it > Duration.ZERO }
        val hasGenres = overview.genres.isNotEmpty()
        if (hasHours) HoursCard(model, content, isNarrow, isWide = !hasGenres)
        if (hasGenres) GenresCard(model, content, isWide = !hasHours)
        if (overview.top.any { it.titles.isNotEmpty() }) TopCard(model, content)
        if (range is StatsRange.Year) CalendarCard(model, content, range.year)
        overview.highlights?.let { HighlightsCard(it, range, model) }
    }
}

/** How much it was, and when. */
@Composable
private fun AmountCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
    isNarrow: Boolean,
) {
    val overview = content.overview
    val filter = content.place.filter
    val range = filter.range
    val measure = filter.measure
    val headline = overview.headline(measure)
    if (range is StatsRange.Day) {
        val timeline = remember(overview, isNarrow) { overview.plays.timeline(range.date, showsUsers(model), isNarrow) }
        StatsCard("time", headline, isWide = true, table = { overview.plays.table(showsUsers(model)) }) {
            Amount(overview, measure, range, model)
            if (timeline != null) StatsTimeline(timeline) { model.onAction(StatsAction.OpenPlay(it)) }
            ImportedNote(model, overview)
        }
        return
    }
    val chart = remember(overview, measure, isNarrow, model.today) { overview.columnChart(measure, isNarrow, model.today, range) }
    StatsCard("time", headline, isWide = true, table = { chart.table(measure, overview.unit) }) {
        Amount(overview, measure, range, model)
        StatsLegend(chart.kinds, chart.beforeLabel.takeIf { overview.before != null })
        StatsColumns(chart, "time", headline, model.today) { model.onAction(StatsAction.OpenRange(it)) }
        // Follows what is chosen, not what is already loaded: a key that is held changes it again and again.
        val days = if (range == StatsRange.AllTime) null else model.filter.range.days(model.today)
        val first = model.options?.first
        if (days != null && first != null && model.hasLongHistory && overview.months.isNotEmpty()) {
            StatsStrip(
                months = overview.months,
                points = remember(overview, measure) { overview.stripPoints(measure) },
                firstDay = first,
                today = model.today,
                range = days,
            ) { model.onAction(StatsAction.SetRange(it)) }
        }
        ImportedNote(model, overview)
    }
}

@Composable
private fun Amount(
    overview: StatsOverview,
    measure: StatsMeasure,
    range: StatsRange,
    model: StatsPageModel,
) {
    Div({ classes("as-stats-amount") }) {
        P {
            B { Text(overview.total.text(measure)) }
            if (measure == StatsMeasure.TIME) {
                overview.total.time
                    .toDays()
                    ?.let { Span { Text(it) } }
            }
            overview.difference(measure, range, model.today)?.let { difference ->
                Small {
                    val isMore = overview.total.value(measure) >= (overview.before?.total?.value(measure) ?: 0.0)
                    BiIcon(if (isMore) "bi-arrow-up-short" else "bi-arrow-down-short")
                    Text(difference)
                }
            }
        }
        StatsFigures(overview.figures())
    }
}

@Composable
private fun ImportedNote(
    model: StatsPageModel,
    overview: StatsOverview,
) {
    if (overview.hasImported) model.options?.importedText()?.let { StatsNote(it) }
}

@Composable
private fun HoursCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
    isNarrow: Boolean,
    isWide: Boolean,
) {
    val overview = content.overview
    val title = overview.hoursTitle(model.isServer)
    val cells = remember(overview, isNarrow) { overview.heatCells(if (isNarrow) 2 else 1) }
    StatsCard("hours", title, isWide, table = { overview.hoursTable() }) {
        key(isNarrow) {
            StatsHeat(cells, WEEKDAYS, title) { cell ->
                model.onAction(StatsAction.OpenHistory(content.place.filter.copy(hours = cell.hours)))
            }
        }
        overview.hoursText()?.let { P({ classes("as-stats-sentence") }) { Text(it) } }
    }
}

@Composable
private fun GenresCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
    isWide: Boolean,
) {
    val filter = content.place.filter
    val rows = remember(content.overview, filter.measure) { content.overview.genres.genreBars(filter.measure) }
    StatsCard("genres", StatsText.GENRES, isWide, table = { rows.table("Genre", filter.measure) }) {
        StatsBars(rows, "genres") { model.onAction(StatsAction.OpenTitles(filter.copy(genre = it))) }
    }
}

@Composable
private fun TopCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
) {
    StatsCard(
        cardId = "top",
        title = StatsText.MOST_PLAYED,
        isWide = true,
        actions = {
            Button({
                classes("as-stats-link")
                type(ButtonType.Button)
                attr(KEY, "all-titles")
                onClick { model.onAction(StatsAction.OpenTitles(content.place.filter)) }
            }) {
                Text("All titles")
                BiIcon("bi-chevron-right")
            }
        },
    ) {
        val lists = content.overview.top.filter { it.titles.isNotEmpty() }
        Div({ classes("as-stats-top") }) {
            lists.forEach { top -> key(top.kind) { TopTitles(top, content, model, hasHeading = lists.size > 1) } }
        }
    }
}

@Composable
private fun TopTitles(
    top: StatsTop,
    content: StatsContent.Overview,
    model: StatsPageModel,
    hasHeading: Boolean,
) {
    // Every title is one, so their number doesn't say anything.
    val measure = content.place.filter.measure
        .takeUnless { it == StatsMeasure.TITLES } ?: StatsMeasure.TIME
    val most = top.titles.maxOf { it.amount.value(measure) }
    Div {
        top.kind?.takeIf { hasHeading }?.let { kind -> H4 { Text(kind.label) } }
        Ul({ classes("as-stats-list") }) {
            top.titles.forEach { title ->
                key(title.id) {
                    Li {
                        StatsTitleItem(
                            title = title,
                            listId = "top",
                            value = title.amount.text(measure),
                            size = if (most > 0) title.amount.value(measure) / most else 0.0,
                        ) { model.onAction(StatsAction.OpenTitle(title.id)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
    year: Int,
) {
    val measure = content.place.filter.measure
    val cells = remember(content.overview, measure, model.today) { content.overview.calendarCells(year, measure, model.today) }
    val title = "Every day of $year"
    StatsCard("calendar", title, isWide = true, table = { cells.calendarTable() }) {
        StatsCalendar(cells, title) { model.onAction(StatsAction.OpenRange(StatsRange.Day(it))) }
    }
}

private val HighlightIcon.icon: String
    get() = when (this) {
        HighlightIcon.STREAK -> "bi-fire"
        HighlightIcon.LONGEST_DAY -> "bi-trophy"
        HighlightIcon.BINGE -> "bi-collection-play"
        HighlightIcon.AGAIN -> "bi-arrow-repeat"
        HighlightIcon.FIRST -> "bi-flag"
    }

@Composable
private fun HighlightsCard(
    highlights: StatsHighlights,
    range: StatsRange,
    model: StatsPageModel,
) {
    val items = remember(highlights, range) { highlights.items(range) }
    if (items.size < FEWEST_HIGHLIGHTS) return
    StatsCard("highlights", StatsText.HIGHLIGHTS, isWide = true) {
        Ul({ classes("as-stats-highlights") }) {
            items.forEach { item ->
                key(item.icon) {
                    Li {
                        Button({
                            type(ButtonType.Button)
                            attr(KEY, "highlight-${item.icon}")
                            onClick { model.onAction(item.action) }
                        }) {
                            BiIcon(item.icon.icon)
                            Span {
                                Small { Text(item.label) }
                                B { Text(item.value) }
                                Small { Text(item.detail) }
                            }
                        }
                    }
                }
            }
        }
    }
}
