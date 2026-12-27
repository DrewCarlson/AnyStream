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
import anystream.components.EmptyState
import anystream.models.api.StatsAmount
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsReview
import anystream.presentation.statistics.ChartTip
import anystream.presentation.statistics.ReviewFact
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsFilter
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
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
import anystream.presentation.statistics.text
import anystream.presentation.statistics.titlesHeading
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** What the year was about. What it didn't have is left out. */
@Composable
internal fun YearInReview(
    model: StatsPageModel,
    content: StatsContent.Review,
) {
    val review = content.review
    if (review.total == StatsAmount()) {
        EmptyState("bi-bar-chart", StatsText.NO_HISTORY, "Nothing was played in ${review.year}.")
        return
    }
    Div({ classes("as-stats-review") }) {
        Section({ classes("is-wide", "is-main") }) {
            P { Text(review.introduction) }
            P({ classes("as-stats-hours") }) { Text(review.hoursText) }
            review.comparisonText?.let { P { Text(it) } }
        }
        review.titlesHeading?.let { heading ->
            Section {
                H3 { Text(heading) }
                BestTitles(review, model)
            }
        }
        review.monthTitle?.let { heading ->
            Section {
                H3 { Text(heading) }
                review.monthText?.let { P { Text(it) } }
                Months(review, model)
            }
        }
        review.genreTitle?.let { heading ->
            Section {
                H3 { Text(heading) }
                StatsBars(remember(review) { review.genreBars() }, "review-genres") { genre ->
                    model.onAction(StatsAction.OpenTitles(StatsFilter(range = StatsRange.Year(review.year), genre = genre)))
                }
            }
        }
        remember(review) { review.facts() }.forEach { fact -> key(fact.title, fact.text) { Section { Fact(fact, model) } } }
        val cells = remember(review, model.today) { review.calendarCells(model.today) }
        val title = "Every day of ${review.year}"
        StatsCard("calendar", title, isWide = true, table = { cells.calendarTable() }) {
            StatsCalendar(cells, title) { model.onAction(StatsAction.OpenRange(StatsRange.Day(it))) }
        }
    }
}

@Composable
private fun BestTitles(
    review: StatsReview,
    model: StatsPageModel,
) {
    Ol({ classes("as-stats-list") }) {
        review.top.forEachIndexed { index, title ->
            key(title.id) {
                Li({ if (index == 0) classes("is-first") }) {
                    StatsTitleItem(title, "review", title.amount.text(StatsMeasure.TIME), size = null) {
                        model.onAction(StatsAction.OpenTitle(title.id))
                    }
                }
            }
        }
    }
}

/** The best month stands out. */
@Composable
private fun Months(
    review: StatsReview,
    model: StatsPageModel,
) {
    val tips = LocalChartTips.current
    val keys = rememberChartKeys(IN_A_ROW)
    val months = remember(review) { review.monthBars() }
    val best = months.maxByOrNull { it.size }
    Div({
        classes("as-stats-review-months")
        attr("role", "group")
        attr("aria-label", "Months")
        keys.attach(this)
    }) {
        months.forEach { month ->
            key(month.key) {
                Button({
                    if (month == best) classes("is-best")
                    val tip = ChartTip(month.value, month.label, spoken = "${month.label}, ${month.value}")
                    chartMark(tips, "review-month-${month.key}", tip) {
                        model.onAction(StatsAction.OpenRange(StatsRange.Month(review.year, month.key)))
                    }
                    if (month.size <= 0) disabled()
                }) {
                    Div { I({ style { height((month.size * 100).percent) } }) }
                    Span { Text(month.label.take(1)) }
                }
            }
        }
    }
}

@Composable
private fun Fact(
    fact: ReviewFact,
    model: StatsPageModel,
) {
    H3 { Text(fact.title) }
    val action = fact.action
    if (action == null) {
        P { Text(fact.text) }
    } else {
        P {
            Button({
                classes("as-stats-text-link")
                type(ButtonType.Button)
                attr(KEY, "review-${fact.title}")
                onClick { model.onAction(action) }
            }) { Text(fact.text) }
        }
    }
}
