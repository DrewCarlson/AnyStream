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
package anystream.db

import anystream.models.MetadataId
import anystream.models.api.DayStats
import anystream.models.api.HistoryEntry
import anystream.models.api.MonthStats
import anystream.models.api.PersonalStats
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class PersonalStatsSummaryTest :
    FunSpec({
        val utc = TimeZoneContext.System.get("UTC")
        val berlin = TimeZoneContext.System.get("Europe/Berlin")

        fun play(
            title: String,
            startedAt: String,
            watched: Duration = 1.hours,
            isComplete: Boolean = true,
            genres: List<String> = emptyList(),
        ): Play {
            val id = MetadataId(title)
            val entry = HistoryEntry(
                id = 0,
                title = title,
                metadataId = id,
                startedAt = Instant.parse(startedAt),
                watched = watched,
                isComplete = isComplete,
            )
            return Play(entry, id, genres = genres)
        }

        fun episode(
            show: String,
            number: Int,
            startedAt: String,
            lastNumber: Int? = null,
            isComplete: Boolean = true,
        ): Play {
            val play = play("$show-$number", startedAt, isComplete = isComplete)
            val showId = MetadataId(show)
            val entry = play.entry.copy(showTitle = show, showId = showId, season = 1, episode = number, lastEpisode = lastNumber)
            return play.copy(entry = entry, showId = showId)
        }

        fun PersonalStats.usedHours() = hours.withIndex().filter { it.value > Duration.ZERO }.associate { it.index to it.value }

        test("a play belongs to the day on which it started, while its hours go past midnight") {
            val stats = summarize(listOf(play("movie", "2025-01-31T22:30:00Z", 2.hours)), berlin)
            stats.longestDay shouldBe DayStats(LocalDate(2025, 1, 31), 2.hours)
            stats.months shouldBe listOf(MonthStats(2025, 1, 2.hours))
            stats.weekdays shouldBe List(7) { if (it == 4) 2.hours else Duration.ZERO }
            stats.usedHours() shouldBe mapOf(23 to 30.minutes, 0 to 1.hours, 1 to 30.minutes)
            summarize(listOf(play("movie", "2025-01-31T23:30:00Z")), berlin).longestDay?.date shouldBe LocalDate(2025, 2, 1)
        }

        test("hours follow the clock when it changes") {
            // From 2:00 it goes on at 3:00.
            summarize(listOf(play("spring", "2025-03-30T00:30:00Z")), berlin).usedHours() shouldBe mapOf(1 to 30.minutes, 3 to 30.minutes)
            // The hour from 2:00 to 3:00 comes twice.
            summarize(listOf(play("autumn", "2025-10-26T00:00:00Z", 3.hours)), berlin).usedHours() shouldBe
                mapOf(2 to 2.hours, 3 to 1.hours)
        }

        test("a streak goes on over New Year, and only counts days of the period") {
            val plays = listOf("2025-12-28", "2025-12-30", "2025-12-31", "2026-01-01", "2026-01-01", "2026-01-02")
                .map { play("movie", "${it}T12:00:00Z") }
            summarize(plays, utc).run {
                longestStreak shouldBe 4
                years shouldBe listOf(2026, 2025)
            }
            summarize(plays, utc, LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)).run {
                longestStreak shouldBe 2
                watched shouldBe 3.hours
                years shouldBe listOf(2026, 2025)
            }
        }

        test("a period without anything still knows the other years") {
            val plays = listOf(play("movie", "2025-06-01T12:00:00Z"))
            summarize(plays, utc, from = LocalDate(2026, 1, 1)) shouldBe PersonalStats(
                weekdays = List(7) { Duration.ZERO },
                hours = List(24) { Duration.ZERO },
                years = listOf(2025),
            )
        }

        test("a title that was seen twice counts once, with all of its time") {
            val plays = listOf(
                play("movie", "2025-06-01T12:00:00Z"),
                play("movie", "2025-06-02T12:00:00Z"),
                play("started", "2025-06-03T12:00:00Z", isComplete = false),
                episode("show", 1, "2025-06-04T12:00:00Z", lastNumber = 2),
                episode("show", 1, "2025-06-05T12:00:00Z", lastNumber = 2),
                episode("show", 3, "2025-06-06T12:00:00Z"),
                episode("other", 1, "2025-06-07T12:00:00Z", isComplete = false),
            )
            summarize(plays, utc).run {
                watched shouldBe 7.hours
                listOf(movies, episodes, shows) shouldBe listOf(1, 3, 2)
                topMovies.map { it.title to it.watched } shouldBe listOf("movie" to 2.hours, "started" to 1.hours)
                topShows.map { Triple(it.title, it.metadataId, it.watched) } shouldBe
                    listOf(Triple("show", MetadataId("show"), 3.hours), Triple("other", MetadataId("other"), 1.hours))
                first?.title shouldBe "movie"
                last?.title shouldBe "other-1"
            }
        }

        test("an episode that was seen in a file with several ones and in its own counts once") {
            val plays = listOf(
                episode("show", 1, "2025-06-04T12:00:00Z", lastNumber = 2),
                episode("show", 2, "2025-06-05T12:00:00Z"),
            )
            summarize(plays, utc).episodes shouldBe 2
            summarize(plays + episode("other", 2, "2025-06-06T12:00:00Z"), utc).episodes shouldBe 3
        }

        test("only the five genres with the most time are listed") {
            val plays = (1..6).map { play("$it", "2025-06-0${it}T12:00:00Z", it.hours, genres = listOf("All", "Genre $it")) }
            summarize(plays, utc).topGenres.map { it.name to it.watched } shouldBe
                listOf("All" to 21.hours, "Genre 6" to 6.hours, "Genre 5" to 5.hours, "Genre 4" to 4.hours, "Genre 3" to 3.hours)
        }
    })
