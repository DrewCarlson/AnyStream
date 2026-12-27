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

import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsBefore
import anystream.models.api.StatsBucket
import anystream.models.api.StatsDay
import anystream.models.api.StatsHighlights
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsMethodAmount
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsReason
import anystream.models.api.StatsReview
import anystream.models.api.StatsStreak
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsUnit
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val today = LocalDate(2025, 12, 20)

private fun bucket(
    from: LocalDate,
    to: LocalDate,
    shows: Duration = Duration.ZERO,
    movies: Duration = Duration.ZERO,
    before: Duration? = null,
): StatsBucket {
    val amounts = listOf(StatsKind.SHOWS to shows, StatsKind.MOVIES to movies)
        .filter { it.second > Duration.ZERO }
        .associate { (kind, time) -> kind to StatsAmount(time, plays = 1, titles = 1) }
    val total = StatsAmount(shows + movies, amounts.size, amounts.size)
    return StatsBucket(from, to, amounts, total, before?.let { StatsAmount(it, 1, 1) })
}

private fun play(
    id: String,
    startedAt: String,
    played: Duration,
    kind: StatsKind = StatsKind.MOVIES,
    user: UserPublic? = null,
    isImported: Boolean = false,
): StatsPlay {
    val start = Instant.parse(startedAt)
    return StatsPlay(
        id = id,
        kind = kind,
        title = "Title $id",
        titleId = MetadataId(id),
        startedAt = start,
        endedAt = start + played,
        played = played,
        user = user,
        isImported = isImported,
    )
}

class StatsChartsTest :
    FunSpec({
        test("the top of an axis is a round number, in hours from an hour on") {
            fun labels(
                measure: StatsMeasure,
                vararg values: Double,
            ) = axisScale(values.toList(), measure).ticks.map { it.label }
            labels(StatsMeasure.TIME, 45.0) shouldBe listOf("50 min", "25 min")
            labels(StatsMeasure.TIME, 61.0) shouldBe listOf("1.2 hr", "0.6 hr")
            labels(StatsMeasure.TIME, 85.0 * 60) shouldBe listOf("100 hr", "50 hr")
            labels(StatsMeasure.PLAYS, 1.0) shouldBe listOf("2", "1")
            labels(StatsMeasure.PLAYS, 1_150.0) shouldBe listOf("1,200", "600")
            labels(StatsMeasure.TIME) shouldBe listOf("2 min", "1 min")
            axisScale(listOf(61.0), StatsMeasure.TIME).top shouldBe 72.0
        }

        test("columns say what they are about and lead there") {
            val overview = StatsOverview(
                from = LocalDate(2025, 11, 1),
                to = LocalDate(2026, 1, 31),
                unit = StatsUnit.MONTH,
                buckets = listOf(
                    bucket(LocalDate(2025, 11, 1), LocalDate(2025, 11, 30), shows = 2.hours, movies = 1.hours, before = 1.hours),
                    bucket(LocalDate(2025, 12, 1), LocalDate(2025, 12, 31), shows = 6.hours),
                    bucket(LocalDate(2026, 1, 1), LocalDate(2026, 1, 31)),
                ),
            )
            val chart = overview.columnChart(StatsMeasure.TIME, isCompact = false, today)
            chart.kinds shouldBe listOf(StatsKind.SHOWS, StatsKind.MOVIES)
            chart.scale.top shouldBe 360.0
            chart.years.shouldBeEmpty()
            val november = chart.columns.first()
            november.range shouldBe StatsRange.Month(2025, 11)
            november.axisLabel shouldBe "Nov"
            november.parts.map { it.kind } shouldBe listOf(StatsKind.SHOWS, StatsKind.MOVIES)
            november.tip.spoken shouldBe "November 2025, 3 hours. Shows 2 hours, Movies 1 hour. Before 1 hour"
            chart.columns.map { it.isFuture } shouldBe listOf(false, false, true)
            rangeOfColumns(chart.columns[1], november, today) shouldBe
                StatsRange.Custom(LocalDate(2025, 11, 1), LocalDate(2025, 12, 31))

            val table = chart.table(StatsMeasure.TIME, StatsUnit.MONTH)
            table.headers shouldBe listOf("Month", "All", "Shows", "Movies", "Before")
            // What is still to come isn't in it, and the newest is first.
            table.rows shouldBe listOf(
                listOf("December 2025", "6 hr", "6 hr", "–", "–"),
                listOf("November 2025", "3 hr", "2 hr", "1 hr", "1 hr"),
            )
        }

        test("a long history has the years below its columns") {
            val quarters = (0 until 6).map { index ->
                val month = index % 4 * 3 + 1
                bucket(LocalDate(2024 + index / 4, month, 1), LocalDate(2024 + index / 4, month + 2, 28), shows = 1.hours)
            }
            val overview = StatsOverview(LocalDate(2024, 1, 1), today, unit = StatsUnit.QUARTER, buckets = quarters)
            val chart = overview.columnChart(StatsMeasure.PLAYS, isCompact = true, today)
            chart.years.map { Triple(it.label, it.firstColumn, it.columnCount) } shouldBe listOf(Triple("2024", 0, 4), Triple("2025", 4, 2))
            chart.columns.first().label shouldBe "Jan – Mar 2024"
            chart.columns.mapNotNull { it.axisLabel }.shouldBeEmpty()
        }

        test("cells of two hours add up, and the busiest hours are told in a sentence") {
            // Fridays from 20:00 to 22:00, the other hour belongs to Monday morning.
            val hours = List(168) { index ->
                when (index) {
                    4 * 24 + 20 -> 6.hours
                    4 * 24 + 21 -> 3.hours
                    8 -> 1.hours
                    else -> Duration.ZERO
                }
            }
            val overview = StatsOverview(today, today, hours = hours)
            val rows = overview.heatCells(length = 2)
            rows shouldHaveSize 7
            rows.first() shouldHaveSize 12
            rows[4][10].tip.spoken shouldBe "Friday, 20:00 to 22:00, 9 hours"
            rows[4][10].level shouldBe MAX_LEVEL
            rows[0][0].level shouldBe 0
            overview.hoursText() shouldBe "90% between 14:00 and 22:00. Most on Fridays, 20:00 to 21:00."
            overview.copy(hours = List(168) { if (it == 3) 4.hours else Duration.ZERO }).hoursText().shouldBeNull()
            StatsOverview(today, today).heatCells(length = 1).shouldBeEmpty()
        }

        test("the calendar has every day of the year from the Monday before") {
            val overview = StatsOverview(
                from = LocalDate(2024, 1, 1),
                to = LocalDate(2024, 12, 31),
                calendar = listOf(StatsDay(LocalDate(2024, 2, 29), StatsAmount(2.hours, 1, 1))),
            )
            val leapYear = overview.calendarCells(2024, StatsMeasure.TIME, today)
            // It starts on a Monday.
            leapYear shouldHaveSize 366
            leapYear
                .filterNotNull()
                .single { it.level > 0 }
                .tip.spoken shouldBe "Thursday, 29 Feb 2024, 2 hours"
            leapYear.calendarTable().rows shouldBe listOf(listOf("Thursday, 29 Feb 2024", "2 hr"))
            overview.calendarCells(2025, StatsMeasure.TIME, today).run {
                take(3) shouldBe listOf(null, null, this[2])
                last()?.isFuture shouldBe true
            }
        }

        test("a day has a line for each kind or person, without what nobody knows the time of") {
            val one = UserPublic(UserId("1"), "one", "One")
            val two = UserPublic(UserId("2"), "two", "Two")
            val plays = listOf(
                play("a", "2025-12-13T18:00:00Z", 2.hours, user = one),
                play("b", "2025-12-13T21:00:00Z", 1.hours, StatsKind.SHOWS, user = one),
                play("c", "2025-12-13T00:00:00Z", 1.hours, user = two, isImported = true),
                play("d", "2025-12-13T20:00:00Z", 1.hours, user = two),
            )
            val date = LocalDate(2025, 12, 13)
            val byKind = plays.timeline(date, byUser = false, isCompact = false, TimeZone.UTC)!!
            byKind.rows.map { it.label to it.bars.size } shouldBe listOf("Shows" to 1, "Movies" to 2)
            byKind.rows
                .first()
                .bars
                .single()
                .tip.label shouldBe "21:00 – 22:00 · 1 hr"
            val byUser = plays.timeline(date, byUser = true, isCompact = false, TimeZone.UTC)!!
            byUser.rows.map { it.label } shouldBe listOf("One", "Two")
            byUser.ticks.first().label shouldBe "16:00"
            plays.filter { it.isImported }.timeline(date, byUser = false, isCompact = false, TimeZone.UTC).shouldBeNull()
        }

        test("amounts are written for people") {
            Duration.ZERO.toAmount() shouldBe "0 min"
            30.seconds.toAmount() shouldBe "Less than a minute"
            200.minutes.toAmount() shouldBe "3 hr 20 min"
            1_234.hours.toAmount() shouldBe "1,234 hr"
            47.hours.toDays().shouldBeNull()
            119.days.toDays() shouldBe "119 days"
            listOf(0, 1, 2_300).map { it.counted("play") } shouldBe listOf("0 plays", "1 play", "2,300 plays")
            listOf(0.0, 0.004, 0.57).map { it.toPercent() } shouldBe listOf("0%", "Less than 1%", "57%")
            1_625_000_000_000.toStorage() shouldBe "1,625 GB"
        }

        test("differences name what they are compared with") {
            StatsRange.Year(2024).beforeText(today) shouldBe "2023"
            // It isn't over, so only a part of the one before is counted.
            StatsRange.Year(2025).beforeText(today) shouldBe "the same part of 2024"
            StatsRange.Last(30).beforeText(today) shouldBe "the 30 days before"
            differenceText(115.0, 100.0, "2024") shouldBe "15% more than 2024"
            differenceText(50.0, 100.0, "2024") shouldBe "50% less than 2024"
            differenceText(100.2, 100.0, "2024") shouldBe "About as much as 2024"
            differenceText(5.0, 0.0, "2024").shouldBeNull()
        }

        test("the review of a year that isn't over names the part it is compared with") {
            val amount = StatsAmount(6.hours, 3, 2)
            val before = StatsBefore(LocalDate(2024, 1, 1), LocalDate(2024, 12, 20), StatsAmount(3.hours, 1, 1), activeDays = 1, days = 355)
            StatsReview(2025, today, amount, before = before).comparisonText shouldBe "100% more than in the same part of 2024."
            StatsReview(2025, LocalDate(2025, 12, 31), amount, before = before).comparisonText shouldBe "100% more than in 2024."
        }

        test("only columns with something in them can be opened") {
            val buckets = listOf(
                bucket(LocalDate(2025, 10, 1), LocalDate(2025, 10, 31)),
                bucket(LocalDate(2025, 11, 1), LocalDate(2025, 11, 30), shows = 1.hours),
            )
            val overview = StatsOverview(LocalDate(2025, 10, 1), today, unit = StatsUnit.MONTH, buckets = buckets)
            overview.columnChart(StatsMeasure.TIME, isCompact = false, today).columns.map { it.canOpen } shouldBe listOf(false, true)
        }

        test("shares of titles are those of the time") {
            val playback = StatsPlayback(
                methods = listOf(
                    StatsMethodAmount(StatsMethod.DIRECT, StatsAmount(3.hours, 9, 1)),
                    StatsMethodAmount(StatsMethod.TRANSCODE, StatsAmount(1.hours, 1, 5)),
                ),
            )
            playback.methodBars(StatsMeasure.TITLES).associate { it.key to (it.value to it.share) }.run {
                get(StatsMethod.DIRECT) shouldBe ("3 hr" to 0.75)
                get(StatsMethod.TRANSCODE) shouldBe ("1 hr" to 0.25)
            }
            playback.methodBars(StatsMeasure.PLAYS).first { it.key == StatsMethod.DIRECT }.share shouldBe 0.9
        }

        test("texts fit to whose statistics they are about") {
            val options = StatsOptions(detailsSince = LocalDate(2025, 11, 1))
            val end = "Older entries only count in “${StatsText.AT_THE_SAME_TIME}”."
            options.detailsSinceText(isPartly = true)?.endsWith(end) shouldBe true
            options.detailsSinceText(isPartly = true, hasPeak = false)?.endsWith("Older entries aren't included.") shouldBe true
            val shows = StatsOverview(today, today, buckets = listOf(bucket(today, today, shows = 1.hours)))
            shows.hoursTitle(isServer = false) shouldBe "When you watch"
            shows.hoursTitle(isServer = true) shouldBe "Busiest hours"
            val music = StatsBucket(today, today, mapOf(StatsKind.MUSIC to StatsAmount(1.hours, 1, 1)), StatsAmount(1.hours, 1, 1))
            shows.copy(buckets = listOf(music)).hoursTitle(isServer = false) shouldBe "When you listen"
            shows.copy(buckets = shows.buckets + music).hoursTitle(isServer = false) shouldBe "When you watch and listen"
        }

        test("an entry only shows what is known about it") {
            val direct = play("a", "2025-12-13T18:00:00Z", 2.hours).copy(isComplete = true)
            direct.facts(isServer = false, TimeZone.UTC).map { it.label to it.value } shouldBe listOf(
                "Started" to "Saturday, 13 Dec 2025, 18:00",
                "Ended" to "20:00",
                "Played" to "2 hr · to the end",
            )
            val transcoded = direct.copy(
                device = "TV",
                isRemote = true,
                method = StatsMethod.TRANSCODE,
                reasons = setOf(StatsReason.BANDWIDTH),
                height = 800,
            )
            transcoded.facts(isServer = false, TimeZone.UTC).map { it.value }.takeLast(4) shouldBe
                listOf("TV", "Outside the home network", "Transcoding · Bandwidth limit", "1080p")
            val imported = direct.copy(isImported = true).facts(isServer = false, TimeZone.UTC)
            imported.map { it.label } shouldBe listOf("Started", "Played", "Source")
        }

        test("an episode is named after its show") {
            val episode = play("a", "2025-12-13T18:00:00Z", 40.minutes, StatsKind.SHOWS)
                .copy(title = "A Quiet Room", subtitle = "Hidden Garden", season = 2, episode = 4, lastEpisode = 5, device = "TV")
            episode.heading shouldBe "Hidden Garden"
            episode.line(isServer = false) shouldBe "S2 E4–E5 · A Quiet Room · TV"
        }

        test("highlights lead to their days, and what there is none of is left out") {
            val streak = StatsStreak(12, LocalDate(2025, 1, 3), LocalDate(2025, 1, 14))
            val items = StatsHighlights(streak = streak).items(StatsRange.AllTime, TimeZone.UTC)
            items.single().run {
                value shouldBe "12 days in a row"
                action shouldBe StatsAction.OpenRange(StatsRange.Custom(streak.from, streak.to))
            }
            StatsHighlights().items(StatsRange.AllTime).shouldBeEmpty()
        }

        test("a title says how much of it was watched") {
            val row = StatsTitleRow(
                id = MetadataId("show"),
                kind = StatsKind.SHOWS,
                title = "Show",
                amount = StatsAmount(5.hours, 8, 1),
                lastPlayed = LocalDate(2025, 2, 1),
                episodesFinished = 7,
                episodeCount = 20,
            )
            val facts = StatsTitle(row, firstPlayed = LocalDate(2025, 1, 3)).facts().map { it.value }
            facts shouldBe listOf("7 of 20", "5 hr", "3 Jan – 1 Feb 2025")
            val movie = row.copy(kind = StatsKind.MOVIES, finished = 1, episodesFinished = null, episodeCount = null)
            StatsTitle(movie, firstPlayed = movie.lastPlayed).facts().map { it.value } shouldContain "1 time"
        }
    })
