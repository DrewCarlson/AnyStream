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
package anystream.presentation

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.DayStats
import anystream.models.api.HistoryEntry
import anystream.models.api.MonthStats
import anystream.models.api.PersonalStats
import anystream.models.api.TitleStats
import anystream.presentation.core.LastLoaded
import anystream.presentation.stats.StatsRow
import anystream.presentation.stats.StatsScreenModel
import anystream.presentation.stats.StatsScreenPresenter
import anystream.presentation.stats.StatsScreenProps
import anystream.presentation.stats.facts
import anystream.presentation.stats.sections
import anystream.presentation.stats.statsPeriod
import anystream.presentation.stats.toSentence
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val STATS = "/api/history/stats"

class StatsScreenPresenterTest :
    FunSpec({
        fun stats(watched: Duration) = json.encodeToString(PersonalStats(watched = watched, years = listOf(2025, 2024)))

        test("a year replaces the last 30 days, and its numbers are never those of another time") {
            val server = FakeServer()
            val presenter = StatsScreenPresenter(server.client())
            val lastLoaded = LastLoaded()
            present({ presenter.model(StatsScreenProps(lastLoaded, "Europe/Berlin")) }) { models ->
                val failed = models.awaitModel<StatsScreenModel> { it.hasFailed }
                failed.periods shouldBe listOf(null to "Last 30 days")
                server.bodies[STATS] = { stats(5.hours) }
                failed.onRetry()
                val recent = models.awaitModel<StatsScreenModel> { it.stats != null && !it.hasFailed }
                recent.stats?.watched shouldBe 5.hours
                recent.periods shouldBe listOf(null to "Last 30 days", 2025 to "2025", 2024 to "2024")

                val answer = CompletableDeferred<Unit>()
                server.bodies[STATS] = {
                    answer.await()
                    stats(9.hours)
                }
                recent.onSelectYear(2024)
                val loading = models.awaitModel<StatsScreenModel> { it.year == 2024 }
                loading.stats.shouldBeNull()
                loading.years shouldBe listOf(2025, 2024)
                answer.complete(Unit)
                models.awaitModel<StatsScreenModel> { it.stats?.watched == 9.hours }.year shouldBe 2024
            }
            server.requests.last().url.parameters.run {
                listOf(get("from"), get("to"), get("zone")) shouldBe listOf("2024-01-01", "2024-12-31", "Europe/Berlin")
            }

            // Returning from a title shows the same year at once.
            server.bodies.remove(STATS)
            present({ presenter.model(StatsScreenProps(lastLoaded)) }) { models ->
                models.awaitModel<StatsScreenModel> { it.year == 2024 }.stats?.watched shouldBe 9.hours
            }
        }

        test("the period includes its first and last day") {
            val today = LocalDate(2024, 3, 1)
            statsPeriod(null, today) shouldBe (LocalDate(2024, 2, 1) to today)
            statsPeriod(2023, today) shouldBe (LocalDate(2023, 1, 1) to LocalDate(2023, 12, 31))
        }

        test("durations are written out") {
            (12.days + 4.hours + 10.minutes).toSentence() shouldBe "12 days, 4 hours"
            1.days.toSentence() shouldBe "1 day"
            (1.hours + 20.minutes).toSentence() shouldBe "1 hour, 20 minutes"
            1.minutes.toSentence() shouldBe "1 minute"
            30.seconds.toSentence() shouldBe "Less than a minute"
        }

        test("facts and sections are written for people") {
            val movie = HistoryEntry(
                id = 1,
                title = "Film",
                metadataId = MetadataId("film"),
                startedAt = Instant.parse("2024-12-31T23:30:00Z"),
                watched = 2.hours,
            )
            val stats = PersonalStats(
                watched = 3.hours,
                movies = 1,
                longestStreak = 1,
                longestDay = DayStats(LocalDate(2025, 1, 1), 2.hours),
                months = listOf(MonthStats(2025, 1, 2.hours), MonthStats(2025, 3, 1.hours)),
                weekdays = List(7) { if (it == 2) 3.hours else Duration.ZERO },
                hours = List(24) { if (it == 0 || it == 23) 1.hours else Duration.ZERO },
                topMovies = listOf(TitleStats("Film", MetadataId("film"), 2.hours), TitleStats("", null, 1.hours)),
                first = movie,
                last = movie,
            )
            stats.facts.map { "${it.label}: ${it.value} ${it.detail}" } shouldBe listOf(
                "Movies: 1 finished",
                "Episodes: 0 finished",
                "Shows: 0 watched",
                "Longest streak: 1 day in a row",
                "Longest day: 2 hr on Jan 1, 2025",
            )

            val sections = stats.sections(2025, TimeZoneContext.System.get("UTC+1"))
            sections.map { it.title } shouldBe listOf("Top movies", "First and last watched", "Months", "Days of the week", "Time of day")
            val (movies, titles, months, weekdays, dayParts) = sections.map { it.rows }
            movies shouldBe listOf(StatsRow("Film", "2 hr", 1f, MetadataId("film")), StatsRow("Unknown title", "1 hr", 0.5f))
            titles shouldBe listOf(StatsRow("Film", "Jan 1, 2025", metadataId = MetadataId("film")))
            months.size shouldBe 12
            months.take(3) shouldBe
                listOf(StatsRow("January", "2 hr", 1f), StatsRow("February", "0 min", 0f), StatsRow("March", "1 hr", 0.5f))
            weekdays.single { it.share == 1f }.label shouldBe "Wednesday"
            dayParts.map { it.label to it.value } shouldBe
                listOf("Night" to "1 hr", "Morning" to "0 min", "Afternoon" to "0 min", "Evening" to "1 hr")

            stats.sections(null).none { it.title == "Months" } shouldBe true
            PersonalStats().sections(null).shouldBeEmpty()
        }
    })
