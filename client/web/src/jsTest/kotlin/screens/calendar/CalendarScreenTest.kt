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
package anystream.screens.calendar

import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeServer
import anystream.PathRouter
import anystream.all
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.CalendarFeedResponse
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import anystream.models.api.NewEpisode
import anystream.models.api.UpcomingEpisode
import anystream.presentation.calendar.CalendarAgenda
import anystream.presentation.calendar.CalendarDay
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarMonth
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarState
import anystream.presentation.calendar.CalendarView
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

private const val FEED = "/api/new-episodes/calendar"
private const val PAGE = "/new-episodes"

class CalendarScreenTest {
    private val root = (document.createElement("div") as HTMLElement).also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val today = LocalDate(2026, 1, 10)
    private val january = YearMonth(2026, 1)
    private var composition: Composition? = null
    private var model by mutableStateOf(CalendarScreenModel(NewEpisodesScreenModel(emptyList()), today = today))

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(
        model: CalendarScreenModel,
        width: Int = 1200,
        router: PathRouter = PathRouter(PAGE),
    ): PathRouter {
        root.style.width = "${width}px"
        this.model =
            model.copy(onSetView = { this.model = this.model.copy(view = it) }, onSelect = { this.model = this.model.copy(selected = it) })
        composition = renderComposable(root) { FakeApp(server.client, router) { CalendarScreen(this@CalendarScreenTest.model) } }
        return router
    }

    private fun item(
        title: String,
        day: Int,
        state: CalendarState = CalendarState.UPCOMING,
    ) = CalendarItem(
        key = title,
        kind = CalendarKind.MOVIE,
        date = LocalDate(2026, 1, day),
        title = title,
        details = "Digital",
        tag = null,
        state = state,
        status = state.label,
        isNew = false,
        isMine = false,
        opens = MetadataId(title),
        posterId = MetadataId(title),
    )

    private fun calendar(
        vararg items: CalendarItem,
        view: CalendarView? = CalendarView.MONTH,
    ): CalendarScreenModel {
        val days = items.groupBy { it.date }
        return CalendarScreenModel(
            newEpisodes = NewEpisodesScreenModel(emptyList()),
            today = today,
            view = view,
            days = days,
            months = listOf(january).associateWith { CalendarMonth(isLoaded = true) },
            agenda = CalendarAgenda(days.map { (date, items) -> CalendarDay(date, date.toCalendarDay(today), items) }),
        )
    }

    private fun texts(selector: String) = root.all(selector).map { it.textContent }

    private val view get() = texts(".as-segments [aria-pressed=true]").single()

    private fun click(text: String) = (root.all("button") + root.all("[role=menuitem]")).first { it.textContent == text }.click()

    private fun day(number: Int) =
        root.all(".as-month-day:not(.is-outside)").first {
            it.querySelector(".as-month-number")?.textContent ==
                "$number"
        }

    @Test
    fun wideWindowsBeginWithTheMonthAndNarrowOnesWithTheAgenda() =
        runTest {
            show(calendar(view = null))
            waitUntil { view == "Month" }
            assertEquals("Month", view)
            root.style.width = "400px"
            waitUntil { view == "Agenda" }
            assertEquals("Agenda", view)
            model = model.copy(view = CalendarView.WEEK)
            waitUntil { view == "Week" }
            assertEquals("Week", view)
        }

    @Test
    fun theViewOfALinkCountsUntilAnotherOneIsChosen() =
        runTest {
            val router = show(calendar(view = CalendarView.WEEK), router = PathRouter("$PAGE?view=month"))
            assertEquals("Month", view)
            click("Agenda")
            waitUntil { view == "Agenda" }
            assertEquals("Agenda", view)
            assertEquals(CalendarView.AGENDA, model.view)
            assertEquals(PAGE, router.path)
        }

    @Test
    fun aDayOfTheMonthOpensAllOfItsTitles() =
        runTest {
            val titles = ('A'..'F').map { item("Movie $it", 14) }
            val router = show(calendar(*titles.toTypedArray(), item("Other", 20, CalendarState.AVAILABLE)))
            waitUntil { root.all(".as-month-more").isNotEmpty() }
            val shown = day(14).all(".as-month-title").size
            assertEquals("+${6 - shown} more", texts(".as-month-more").single())
            assertEquals("Other, Digital, Available", day(20).all(".as-month-title").single().getAttribute("aria-label"))
            assertEquals("Wednesday, January 14, 6 releases", day(14).all("button").first().getAttribute("aria-label"))

            root.all(".as-month-more").single().click()
            waitUntil { root.all("[role=dialog] li").size == 6 }
            assertEquals(6, root.all("[role=dialog] li").size)
            // Another day takes its place.
            day(20).all("button").first().click()
            waitUntil { root.all("[role=dialog] li").size == 1 }
            assertEquals(listOf<String?>("Tue, Jan 20"), texts("[role=dialog] h2"))
            document.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "Escape", bubbles = true)))
            waitUntil { root.all("[role=dialog]").isEmpty() }
            assertTrue(root.all("[role=dialog]").isEmpty())
            assertEquals(day(20).all("button").first(), document.activeElement)

            day(20).all("a").single().click()
            assertEquals(listOf("/media/Other"), router.opened)
        }

    @Test
    fun todayIsMarkedInEveryView() =
        runTest {
            show(calendar(item("Movie", 10)))

            fun marked() = root.all("[aria-current=date]")
            waitUntil { marked().isNotEmpty() }
            assertEquals("10", marked().single().textContent)
            model = model.copy(view = CalendarView.WEEK)
            waitUntil { root.all(".as-week").isNotEmpty() }
            assertEquals("Sat10", marked().single().textContent)
            root.style.width = "400px"
            waitUntil { root.all(".as-day-picker").isNotEmpty() }
            assertEquals("Saturday, January 10, 1 release", marked().single().getAttribute("aria-label"))
        }

    @Test
    fun narrowWindowsListTheChosenDay() =
        runTest {
            show(calendar(*Array(5) { item("Movie $it", 14) }), width = 400)
            waitUntil { root.all(".as-day-picker").isNotEmpty() }
            assertEquals(listOf<String?>("Today"), texts(".as-selected-day h2"))
            assertTrue("No releases" in root.textContent.orEmpty())
            val button = root.all(".as-day-picker button").first { "January 14" in it.getAttribute("aria-label").orEmpty() }
            assertEquals(3, button.all(".as-day-dots span").size)
            button.click()
            waitUntil { root.all(".as-selected-day li").isNotEmpty() }
            assertEquals(5, root.all(".as-selected-day li").size)
            assertEquals(listOf<String?>("Wed, Jan 14"), texts(".as-selected-day h2"))
        }

    @Test
    fun anEmptyMonthLeadsToTheNextRelease() =
        runTest {
            val next = LocalDate(2026, 3, 3)
            show(calendar().copy(months = mapOf(january to CalendarMonth(isLoaded = true, nextDate = next))))
            waitUntil { "Nothing comes out this month." in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Nothing comes out this month.")
            click("Next release: Mar 3")
            assertEquals(next, model.selected)
        }

    @Test
    fun anEmptyWeekLeadsToTheNextReleaseOfItsMonth() =
        runTest {
            show(calendar(item("Movie", 28), view = CalendarView.WEEK))
            waitUntil { "Nothing comes out this week." in root.textContent.orEmpty() }
            click("Next release: Jan 28")
            assertEquals(LocalDate(2026, 1, 28), model.selected)
        }

    @Test
    fun aMonthThatIsNotLoadedIsNotEmpty() =
        runTest {
            var retries = 0
            show(calendar().copy(months = emptyMap()))
            waitUntil { root.all(".as-month-skeleton").isNotEmpty() }
            assertTrue(root.all(".as-month-skeleton").isNotEmpty())
            assertTrue("Nothing comes out" !in root.textContent.orEmpty())
            model = model.copy(months = mapOf(january to CalendarMonth(hasFailed = true)), onRetry = { retries++ })
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            click("Try again")
            assertEquals(1, retries)
            assertTrue("Nothing comes out" !in root.textContent.orEmpty())
        }

    @Test
    fun theAgendaLoadsMoreAtItsEndOnce() =
        runTest {
            var loads = 0
            val agenda = calendar(item("Movie", 14), view = CalendarView.AGENDA)
            show(agenda.copy(agenda = agenda.agenda.copy(hasLater = true, isLoading = true), onLoadLater = { loads++ }))
            settle()
            assertEquals(0, loads)
            model = model.copy(agenda = model.agenda.copy(isLoading = false))
            waitUntil { loads > 0 }
            settle()
            assertEquals(1, loads)
            assertEquals(listOf<String?>("Wed, Jan 14"), texts(".as-agenda h2"))
            assertEquals(listOf<String?>("Upcoming"), texts(".as-agenda .as-calendar-status"))
        }

    @Test
    fun earlierDaysAreOnlyOfferedWhenThereAreSome() =
        runTest {
            var loads = 0
            show(calendar(view = CalendarView.AGENDA))
            waitUntil { "Nothing is coming up" in root.textContent.orEmpty() }
            assertTrue("Earlier" !in texts("button"))
            model = model.copy(agenda = model.agenda.copy(hasEarlier = true), onLoadEarlier = { loads++ })
            waitUntil { "Earlier" in texts("button") }
            click("Earlier")
            assertEquals(1, loads)
        }

    @Test
    fun filtersAreShownAndTakenBack() =
        runTest {
            fun CalendarScreenModel.filtering() =
                copy(
                    onSetScope = { model = model.copy(scope = it) },
                    onSetKinds = { model = model.copy(kinds = it) },
                )
            show(calendar().filtering())
            waitUntil { root.all("[aria-label=Filter]").isNotEmpty() }
            root.all("button[aria-label=Filter]").single().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            click("Mine")
            click("Movies")
            click("Done")
            assertEquals(CalendarScope.MINE to setOf(CalendarKind.MOVIE), model.scope to model.kinds)

            fun chips() = texts("[aria-label='Active filters'] button")
            waitUntil { chips().size == 2 }
            assertEquals(listOf<String?>("Mine", "Movies"), chips())
            root.all("[aria-label='Remove Movies']").single().click()
            assertEquals(CalendarKind.entries.toSet(), model.kinds)
        }

    @Test
    fun whatHasArrivedIsAboveTheCalendar() =
        runTest {
            val now = Clock.System.now()
            val episodes = listOf(
                NewEpisode(MetadataId("e2"), "Second", MetadataId("show"), "Show", 1, 2, now, isNew = true),
                NewEpisode(MetadataId("e1"), "Pilot", MetadataId("show"), "Show", 1, 1, now),
            )
            show(calendar().copy(newEpisodes = NewEpisodesScreenModel(episodes)))
            waitUntil { root.all(".as-shelf li").isNotEmpty() }
            assertEquals(listOf("/media/e2"), root.all(".as-shelf .as-poster-link").map { it.getAttribute("href") })
            root.all(".as-section-link").single().click()
            waitUntil { view == "New episodes" }
            assertEquals(2, root.all(".as-list-row").size)
            assertTrue(root.all(".as-shelf").isEmpty())
            // Only a link leads there, the page opens as before.
            assertEquals(CalendarView.MONTH, model.view)
        }

    @Test
    fun olderServersOnlyHaveNewEpisodes() =
        runTest {
            show(calendar().copy(isSupported = false))
            waitUntil { root.all("h1").isNotEmpty() }
            assertEquals(listOf<String?>("New episodes"), texts("h1"))
            assertTrue(root.all(".as-segments").isEmpty())
            assertNull(root.querySelector("[aria-label=Filter]"))
        }

    @Test
    fun upcomingEpisodesLeadToTheirPage() =
        runTest {
            val episode = UpcomingEpisode(MetadataId("e1"), "Pilot", MetadataId("show"), "Show", 1, 1, LocalDate(2020, 1, 5))
            val router =
                show(calendar(view = CalendarView.NEW_EPISODES).copy(newEpisodes = NewEpisodesScreenModel(emptyList(), listOf(episode))))
            waitUntil { root.all("li").size == 1 }
            assertContains(texts("h3"), "Sun, Jan 5, 2020")
            root.all("li a").single().click()
            assertEquals(listOf("/media/e1"), router.opened)
            // The server has no link for calendar apps.
            waitUntil { "GET $FEED" in server.requests }
            root.all("[aria-label=More]").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            assertEquals(listOf<String?>("Followed shows"), texts("[role=menuitem]"))
        }

    @Test
    fun theCalendarLinkIsTurnedOnAndOff() =
        runTest {
            server.bodies[FEED] = json.encodeToString(CalendarFeedResponse())
            show(calendar())
            waitUntil { "GET $FEED" in server.requests }
            settle()
            root.all("[aria-label=More]").single().click()
            waitUntil { root.all("[role=menuitem]").size == 2 }
            click("Calendar link")

            fun buttons() = texts("dialog button")
            waitUntil { "Create a link" in buttons() }
            server.answers["POST $FEED"] = json.encodeToString(CalendarFeedResponse("/api/calendar/a.ics"))
            click("Create a link")
            waitUntil { "Copy link" in buttons() }
            click("Remove link")
            waitUntil { "Create a link" in buttons() }
            assertContains(server.requests, "DELETE $FEED")
        }
}
