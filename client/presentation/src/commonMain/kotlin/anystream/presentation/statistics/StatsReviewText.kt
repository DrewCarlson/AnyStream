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
package anystream.presentation.statistics

import anystream.models.api.StatsAmount
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsReview
import kotlinx.datetime.LocalDate
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** One thing that the year had, like "41 days in a row". */
data class ReviewFact(
    val title: String,
    val text: String,
    /** Where it leads, null when there is nothing more to see. */
    val action: StatsAction? = null,
)

/** Like "2026 in review". */
fun reviewTitle(year: Int): String = "$year in review"

fun StatsReview.subtitle(today: LocalDate): String =
    listOfNotNull("Up to today.".takeIf { year == today.year }, StatsText.OWN).joinToString(" ")

/** What stands above [hoursText]. */
val StatsReview.introduction: String get() = if (artist == null) "You watched for" else "You watched and listened for"

val StatsReview.hoursText: String
    get() = if (total.time < 1.hours) total.time.toAmount() else (total.time / 1.hours).roundToInt().counted("hour")

/** Like "That is 25 days, 11% more than in 2024.", null when there is nothing to add. */
val StatsReview.comparisonText: String?
    get() {
        val days = total.time.toDays()?.let { "That is $it" }
        // A year that isn't over is only compared with as much of the one before.
        val beforeText = if (to < LocalDate(year, 12, 31)) "in the same part of ${year - 1}" else "in ${year - 1}"
        val before = before?.let { differenceText(total.time / 1.minutes, it.total.time / 1.minutes, beforeText) }
        return listOfNotNull(days, before).joinToString().ifEmpty { null }?.plus(".")
    }

/** Null when nothing was played. */
private val StatsReview.bestMonth: Int?
    get() = months.maxByOrNull { it.amount.time }?.takeIf { it.amount.time > Duration.ZERO }?.month

/** Like "December was your month". */
val StatsReview.monthTitle: String? get() = bestMonth?.let { "${MONTH_NAMES[it - 1]} was your month" }

/** Like "85 hr, 14% of the year". */
val StatsReview.monthText: String?
    get() {
        val time = months.firstOrNull { it.month == bestMonth }?.amount?.time ?: return null
        return "${time.toAmount()}, ${(time / total.time).toPercent()} of the year"
    }

/** Every month of the year, the best one is as high as possible. The key is its number. */
fun StatsReview.monthBars(): List<BarRow<Int>> {
    val amounts = months.associate { it.month to it.amount }
    return (1..MONTH_NAMES.size)
        .map { it to (amounts[it] ?: StatsAmount()) }
        .toBars(StatsMeasure.TIME, { it.first }, { MONTH_NAMES[it.first - 1] }, { it.second })
}

/** Like "Drama above all". */
val StatsReview.genreTitle: String? get() = genres.firstOrNull()?.let { "${it.name} above all" }

/** The three with the most time. */
fun StatsReview.genreBars(): List<BarRow<String>> = genres.take(3).genreBars(StatsMeasure.TIME)

val StatsReview.titlesHeading: String? get() = if (top.isEmpty()) null else "Your title of the year"

/** Everything else, without what the year didn't have. */
fun StatsReview.facts(): List<ReviewFact> =
    listOfNotNull(
        if (videoTitles > 0) {
            ReviewFact(
                title = newTitles.counted("new title"),
                text = "You watched ${videoTitles.toNumber()} movies and shows, ${newTitles.toNumber()} of them for the first time.",
            )
        } else {
            null
        },
        binge?.let {
            ReviewFact(
                title = "${it.episodes.counted("episode")} in one day",
                text = "${it.title.title}, on ${it.date.toText(hasYear = false)}",
                action = StatsAction.OpenRange(StatsRange.Day(it.date)),
            )
        },
        streak?.let {
            ReviewFact(
                title = "${it.days.counted("day")} in a row",
                text = "Your longest streak, ${it.from.toText(hasYear = false)} – ${it.to.toText(hasYear = false)}",
                action = StatsAction.OpenRange(StatsRange.of(it.from, it.to)),
            )
        },
        longestDay?.let {
            ReviewFact(
                title = it.amount.time.toAmount(),
                text = "Your longest day, ${it.date.toText(hasYear = false, hasWeekday = true)}",
                action = StatsAction.OpenRange(StatsRange.Day(it.date)),
            )
        },
        artist?.let {
            ReviewFact(it.name, "Your most played artist, ${it.time.toAmount()} and ${it.tracks.counted("track")}.")
        },
    )
