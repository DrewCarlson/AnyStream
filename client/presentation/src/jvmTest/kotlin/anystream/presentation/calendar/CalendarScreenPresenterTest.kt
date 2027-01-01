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
package anystream.presentation.calendar

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.json
import anystream.models.api.CalendarEntry
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarResponse
import anystream.models.api.CalendarScope
import anystream.models.api.NewEpisodesResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.newepisodes.NewEpisodesScreenPresenter
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.ktor.client.request.HttpRequestData
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.YearMonth
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val CALENDAR = "/api/calendar"

private class FakeClock(
    var time: Instant,
) : Clock {
    override fun now(): Instant = time
}

/** Answers like the server, from a list of [entries]. */
private class FakeCalendar(
    var entries: List<CalendarEntry>,
    private val limit: Int = Int.MAX_VALUE,
) {
    val server = FakeServer()
    val asked: List<HttpRequestData> get() = server.requests.filter { it.url.encodedPath == CALENDAR }

    init {
        server.bodies["/api/new-episodes"] = { json.encodeToString(NewEpisodesResponse()) }
        server.bodies["/api/new-episodes/count"] = { """{"count":0}""" }
        server.bodies[CALENDAR] = { answer() }
    }

    fun answer(): String {
        val parameters = asked.last().url.parameters
        val from = LocalDate.parse(parameters["from"]!!)
        val to = LocalDate.parse(parameters["to"]!!)
        val known = entries
            .filter { it.kind!!.name.lowercase() in parameters["kinds"]!!.split(',') }
            .filter { it.isMine || parameters["scope"] == "all" }
        val found = known.filter { it.date in from..to }
        return json.encodeToString(
            CalendarResponse(
                entries = found.take(limit),
                nextDate = known.map { it.date }.filter { it > to }.minOrNull(),
                previousDate = known.map { it.date }.filter { it < from }.maxOrNull(),
                isComplete = found.size <= limit,
            ),
        )
    }

    fun months(): List<String> = asked.map { it.url.parameters["from"]!! }
}

private fun createPresenter(client: AnyStreamClient) = CalendarScreenPresenter(client, NewEpisodesScreenPresenter(client))

private suspend fun StateFlow<Any>.await(isExpected: (CalendarScreenModel) -> Boolean) = awaitModel<CalendarScreenModel>(isExpected)

private val CalendarScreenModel.isReady: Boolean get() = months.size >= 3 && !agenda.isLoading && !newEpisodes.isLoading

class CalendarScreenPresenterTest :
    FunSpec({
        val clock = FakeClock(Instant.parse("2026-01-10T12:00:00Z"))
        beforeTest { clock.time = Instant.parse("2026-01-10T12:00:00Z") }

        fun props(
            lastLoaded: LastLoaded = LastLoaded(),
            zone: () -> TimeZone = { TimeZone.UTC },
            isVisible: Boolean = true,
        ) = CalendarScreenProps(lastLoaded, isVisible, clock, zone, DayOfWeek.MONDAY)

        fun days(vararg dates: String) = dates.mapIndexed { index, date -> createEpisode(LocalDate.parse(date), index + 1) }

        test("the month of today and those beside it are loaded") {
            val calendar =
                FakeCalendar(days("2025-12-31", "2026-01-10", "2026-01-12", "2026-01-13", "2026-01-14", "2026-01-15", "2026-02-01"))
            val presenter = createPresenter(calendar.server.client())
            present({ presenter.model(props()) }) { models ->
                val model = models.await { it.isReady }
                model.today shouldBe LocalDate(2026, 1, 10)
                model.month shouldBe YearMonth(2026, 1)
                model.view shouldBe null
                model.days.keys.map { "$it" } shouldContainExactlyInAnyOrder calendar.entries.map { "${it.date}" }
                model.selectedItems.single().details shouldBe "S2 · E2 · Episode 2"
                calendar.months().shouldContainExactlyInAnyOrder("2026-01-01", "2026-02-01", "2025-12-01")
                calendar.months().first() shouldBe "2026-01-01"

                model.onMoveMonths(1)
                val next = models.await { it.month == YearMonth(2026, 2) && YearMonth(2026, 3) in it.months }
                next.selected shouldBe LocalDate(2026, 2, 10)
                next.isMonthEmpty shouldBe false
                next.onMoveMonths(1)
                models.await { it.month == YearMonth(2026, 3) && it.isMonthEmpty && YearMonth(2026, 4) in it.months }.onToday()
                models.await { it.selected == it.today }
            }
        }

        test("the agenda starts today and grows over months without releases") {
            val calendar =
                FakeCalendar(
                    days(
                        "2025-06-03",
                        "2026-01-02",
                        "2026-01-09",
                        "2026-01-12",
                        "2026-07-01",
                        "2026-07-02",
                        "2026-07-03",
                        "2026-07-04",
                        "2027-03-01",
                    ),
                )
            val presenter = createPresenter(calendar.server.client())
            present({ presenter.model(props()) }) { models ->
                fun CalendarAgenda.dates() = days?.map { "${it.date}" }
                val first = models.await { it.isReady }.agenda
                first.dates() shouldBe listOf("2026-01-12", "2026-07-01", "2026-07-02", "2026-07-03", "2026-07-04")
                first.days!!.first().label shouldBe "Mon, Jan 12"
                (first.hasEarlier to first.hasLater) shouldBe (true to true)
                // Months without releases aren't loaded for it.
                calendar.months().shouldContainExactlyInAnyOrder("2026-01-01", "2025-12-01", "2026-02-01", "2026-07-01")

                models.await { it.isReady }.onLoadLater()
                val later = models.await { it.isReady && it.agenda.days?.size == 6 }
                later.agenda.hasLater shouldBe false
                later.onLoadEarlier()
                val earlier = models.await { it.isReady && it.agenda.days?.size == 8 }
                earlier.agenda.dates()!!.take(2) shouldBe listOf("2026-01-02", "2026-01-09")
                earlier.onLoadEarlier()
                val all = models.await { it.isReady && it.agenda.days?.size == 9 }
                all.agenda.hasEarlier shouldBe false
            }
        }

        test("an agenda without releases is empty instead of loading") {
            val presenter = createPresenter(FakeCalendar(emptyList()).server.client())
            present({ presenter.model(props()) }) { models ->
                models.await { it.agenda.days == null }
                val model = models.await { it.isReady && it.agenda.days != null }
                model.agenda.days shouldBe emptyList()
                model.agenda.hasLater shouldBe false
                model.isMonthEmpty shouldBe true
            }
        }

        test("today is the day where the user is, and changes at midnight") {
            clock.time = Instant.parse("2026-01-31T23:59:30Z")
            val calendar = FakeCalendar(days("2026-01-31", "2026-02-01"))
            val presenter = createPresenter(calendar.server.client())
            present({ presenter.model(props(zone = { TimeZoneContext.System.get("UTC-5") })) }) { models ->
                models.await { it.isReady }.today shouldBe LocalDate(2026, 1, 31)
            }
            present({ presenter.model(props(zone = { TimeZoneContext.System.get("UTC+9") })) }) { models ->
                val model = models.await { it.isReady }
                model.today shouldBe LocalDate(2026, 2, 1)
                model.agenda.days!!.map { it.label } shouldBe listOf("Today")
            }
            present({ presenter.model(props()) }) { models ->
                val before = models.await { it.isReady }
                before.today shouldBe LocalDate(2026, 1, 31)
                before.days
                    .getValue(before.today)
                    .single()
                    .state shouldBe CalendarState.UPCOMING
                clock.time = Instant.parse("2026-02-01T00:00:01Z")
                val after = models.await { it.today == LocalDate(2026, 2, 1) && it.isReady }
                after.selected shouldBe after.today
                after.agenda.days!!.map { it.label } shouldBe listOf("Today")
                after.days
                    .getValue(LocalDate(2026, 1, 31))
                    .single()
                    .state shouldBe CalendarState.NOT_AVAILABLE
            }
        }

        test("the filter and the view are remembered on the device") {
            val calendar = FakeCalendar(
                days("2026-01-11", "2026-01-12").mapIndexed { index, entry -> entry.copy(isMine = index == 0) } +
                    createEpisode(LocalDate(2026, 1, 13), show = "movie").copy(kind = CalendarKind.MOVIE, isMine = true),
            )
            val client = calendar.server.client()
            present({ createPresenter(client).model(props()) }) { models ->
                val model = models.await { it.isReady && it.days.size == 3 }
                model.isFiltered shouldBe false
                model.onSetScope(CalendarScope.MINE)
                val mine = models.await { it.isReady && it.days.size == 2 }
                mine.isFiltered shouldBe true
                mine.onSetKinds(emptySet())
                mine.onSetKinds(setOf(CalendarKind.MOVIE))
                models.await { it.isReady && it.days.size == 1 }.onSetView(CalendarView.WEEK)
                models.await { it.view == CalendarView.WEEK }
            }
            present({ createPresenter(client).model(props()) }) { models ->
                val model = models.await { it.isReady }
                Triple(model.view, model.scope, model.kinds) shouldBe
                    Triple(CalendarView.WEEK, CalendarScope.MINE, setOf(CalendarKind.MOVIE))
                model.days.size shouldBe 1
            }
        }

        test("a failure can be tried again") {
            val calendar = FakeCalendar(days("2026-01-10"))
            calendar.server.bodies.remove(CALENDAR)
            val presenter = createPresenter(calendar.server.client())
            present({ presenter.model(props()) }) { models ->
                val failed = models.await { it.monthState.hasFailed && it.agenda.hasFailed }
                failed.isSupported shouldBe true
                failed.agenda.days shouldBe null
                calendar.server.bodies[CALENDAR] = { calendar.answer() }
                failed.onRetry()
                val model = models.await { it.isReady && it.monthState.isLoaded }
                model.monthState.hasFailed shouldBe false
                model.agenda.hasFailed shouldBe false
            }
        }

        test("an older server only has the list of new episodes") {
            val calendar = FakeCalendar(emptyList())
            calendar.server.bodies[CALENDAR] = { "<html></html>" }
            calendar.server.contentTypes[CALENDAR] = "text/html"
            val presenter = createPresenter(calendar.server.client())
            present({ presenter.model(props()) }) { models ->
                models.await { !it.isSupported && it.newEpisodes.episodes != null }
            }
            calendar.asked.size shouldBe 1
        }

        test("an unexpected answer doesn't replace a calendar that was loaded") {
            val calendar = FakeCalendar(days("2026-01-10"))
            val presenter = createPresenter(calendar.server.client())
            present({ presenter.model(props()) }) { models ->
                val loaded = models.await { it.isReady }
                calendar.server.bodies[CALENDAR] = { "<html></html>" }
                calendar.server.contentTypes[CALENDAR] = "text/html"
                loaded.onMoveMonths(2)
                val failed = models.await { it.month == YearMonth(2026, 3) && it.monthState.hasFailed }
                failed.isSupported shouldBe true
                calendar.server.contentTypes.remove(CALENDAR)
                calendar.server.bodies[CALENDAR] = { calendar.answer() }
                failed.onRetry()
                models.await { it.monthState.isLoaded }.isSupported shouldBe true
            }
        }

        test("returning to it loads what has changed, and shows what was there until then") {
            val calendar = FakeCalendar(days("2026-01-10"))
            val presenter = createPresenter(calendar.server.client())
            val lastLoaded = LastLoaded()
            var props by mutableStateOf(props(lastLoaded))
            present({ presenter.model(props) }) { models ->
                models.await { it.isReady }.onSelect(LocalDate(2026, 1, 20))
                models.await { it.selected.day == 20 }
                calendar.entries = days("2026-01-10", "2026-01-11")
                props = props.copy(isVisible = false)
                delay(1.seconds)
                props = props.copy(isVisible = true)
                models.await { it.days.size == 2 }
            }
            calendar.entries = days("2026-01-10", "2026-01-11", "2026-01-12")
            present({ presenter.model(props(lastLoaded)) }) { models ->
                val kept = models.awaitModel<CalendarScreenModel>()
                kept.selected.day shouldBe 20
                kept.days.size shouldBe 2
                models.await { it.days.size == 3 }
            }
        }

        test("a month with too many entries is loaded in parts") {
            val calendar = FakeCalendar((1..31).map { createEpisode(LocalDate(2026, 1, it), it) }, limit = 10)
            val response = calendar.server
                .client()
                .calendar
                .get(LocalDate(2026, 1, 1), LocalDate(2026, 1, 31))
            response.entries.map { it.date.day } shouldBe (1..31).toList()
            response.isComplete shouldBe true
            // A single day can't be divided.
            val crowded = FakeCalendar((1..3).map { createEpisode(LocalDate(2026, 1, 5), it) }, limit = 2)
            crowded.server.client().calendar.get(LocalDate(2026, 1, 1), LocalDate(2026, 1, 31)).run {
                entries.size shouldBe 2
                isComplete shouldBe false
            }
            val year = calendar.server
                .client()
                .calendar
                .get(LocalDate(2025, 6, 1), LocalDate(2026, 6, 1))
            year.entries.size shouldBe 31
        }
    })
