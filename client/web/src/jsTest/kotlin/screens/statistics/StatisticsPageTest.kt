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
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import anystream.FakeApp
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.LocalMobileNavigation
import anystream.components.MobileNavigationState
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsBucket
import anystream.models.api.StatsDay
import anystream.models.api.StatsDeviceAmount
import anystream.models.api.StatsGenre
import anystream.models.api.StatsHighlights
import anystream.models.api.StatsKind
import anystream.models.api.StatsMethod
import anystream.models.api.StatsMethodAmount
import anystream.models.api.StatsMonth
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPerson
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsPlays
import anystream.models.api.StatsStreak
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTitles
import anystream.models.api.StatsUnit
import anystream.screens.settings.sections.PlaybackStatisticsSection
import anystream.waitUntil
import app.softwork.routingcompose.Path
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Remembers addresses like a browser. */
private class AddressRouter(
    start: String,
) : Router {
    val address = mutableStateOf(start)
    private val former = mutableListOf<String>()

    override val currentPath get() = Path(address.value.substringBefore('?'), null)

    override fun navigate(
        to: String,
        hide: Boolean,
        replace: Boolean,
    ) {
        if (!replace) former += address.value
        address.value = to
    }

    fun goBack() {
        address.value = former.removeLast()
    }

    @Composable
    override fun getPath(initPath: String) = address
}

class StatisticsPageTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var router = AddressRouter("/")
    private var composition: Composition? = null
    private val amount = StatsAmount(10.hours, 5, 2)
    private val user = UserPublic(UserId("ann"), "ann", "Ann")

    /** All in the past, so that nothing depends on the day of the test. */
    private val first = LocalDate(2024, 1, 1)
    private val months = List(12) { first.plus(it, DateTimeUnit.MONTH) }
    private val play = StatsPlay(
        id = "1",
        kind = StatsKind.MOVIES,
        title = "Film",
        titleId = MetadataId("film"),
        startedAt = Instant.parse("2024-03-05T12:00:00Z"),
        endedAt = Instant.parse("2024-03-05T13:00:00Z"),
        played = 60.minutes,
    )

    private var hours = List(168) { if (it == 21) 8.hours else 1.minutes }
    private var highlights = StatsHighlights()

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(
        isServer: Boolean = false,
        isNarrow: Boolean = false,
        address: String = "/",
    ) {
        val options = StatsOptions(
            first = first,
            years = listOf(2024),
            kinds = listOf(StatsKind.SHOWS, StatsKind.MOVIES),
            devices = listOf("Living room TV", "Phone"),
            users = if (isServer) listOf(user, UserPublic(UserId("ben"), "ben", "Ben")) else emptyList(),
            detailsSince = LocalDate(2024, 6, 1),
        )
        val overview = StatsOverview(
            from = first,
            to = LocalDate(2024, 12, 31),
            total = amount,
            activeDays = 20,
            days = 366,
            unit = StatsUnit.MONTH,
            buckets = months.map { from ->
                val to = from.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
                StatsBucket(from, to, mapOf(StatsKind.SHOWS to amount, StatsKind.MOVIES to amount), StatsAmount(20.hours, 10, 4))
            },
            months = months.map { StatsMonth(it.year, it.month.ordinal + 1, amount) },
            hours = hours,
            highlights = highlights,
            genres = listOf(StatsGenre("Drama", amount), StatsGenre("Comedy", StatsAmount(1.hours, 1, 1))),
        )
        val path = if (isServer) "/api/admin/statistics" else "/api/statistics"
        server.bodies["$path/options"] = json.encodeToString(options)
        server.bodies["$path/overview"] = json.encodeToString(overview)
        server.bodies["$path/titles"] = json.encodeToString(StatsTitles(genres = listOf("Drama")))
        server.bodies["$path/plays"] = json.encodeToString(StatsPlays(listOf(play), total = StatsAmount(60.minutes, 1, 1)))
        if (isServer) server.session.writePermissions(setOf(Permission.Global))
        router = AddressRouter(address)
        val navigation = MobileNavigationState().apply { mobile = isNarrow }
        composition = renderComposable(root) {
            FakeApp(server.client, router) {
                CompositionLocalProvider(LocalMobileNavigation provides navigation) {
                    if (isServer) PlaybackStatisticsSection() else StatisticsPage(isServer = false)
                }
            }
        }
    }

    private fun button(name: String) = root.all("button").first { it.textContent == name || it.getAttribute("aria-label") == name }

    private fun columns() = root.all("[data-card=time] .as-stats-column")

    private fun HTMLElement.press(
        key: String,
        shift: Boolean = false,
    ) = dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, shiftKey = shift, bubbles = true, cancelable = true)))

    private fun HTMLSelectElement.choose(name: String) {
        selectedIndex = all("option").indexOfFirst { it.textContent == name }
        dispatchEvent(Event("change", js("({ bubbles: true })")))
    }

    private fun HTMLElement.point(
        type: String,
        share: Double,
    ) {
        val bounds = getBoundingClientRect()
        val x = bounds.left + bounds.width * share
        val options = js("({ bubbles: true, pointerType: 'mouse', button: 0 })")
        options.clientX = x
        val create = js("(function(type, options) { return new PointerEvent(type, options) })")
        dispatchEvent(create(type, options).unsafeCast<Event>())
    }

    @Test
    fun aColumnLeadsToItsTimeAndBack() =
        runTest {
            show()
            waitUntil { columns().size == 12 }
            assertContains(columns()[2].getAttribute("aria-label").orEmpty(), "March 2024")
            columns()[2].focus()
            columns()[2].click()
            waitUntil { "2024-03-01_2024-03-31" in router.address.value && root.all(".as-stats-path").isNotEmpty() }
            assertEquals("/?time=2024-03-01_2024-03-31", router.address.value)
            assertEquals(listOf("All time", "2024", "March"), root.all(".as-stats-path button, .as-stats-path span").map { it.textContent })

            router.goBack()
            waitUntil { root.all(".as-stats-path").isEmpty() }
            assertEquals("/", router.address.value)
        }

    @Test
    fun anAddressOpensWhatWasChosen() =
        runTest {
            show(address = "/?view=history&genre=Drama&device=Phone")
            waitUntil { root.all("[data-key=play-1]").isNotEmpty() }
            assertEquals("History", root.all("[role=tab][aria-selected=true]").single().textContent)
            assertTrue(root.all("[aria-label='Remove Drama']").isNotEmpty())
            val device = root.all("select[aria-label=Device]").single() as HTMLSelectElement
            assertEquals("Phone", device.selectedOptions.item(0)?.textContent)

            // The other filters stay in the other tabs.
            button("Overview").click()
            waitUntil { columns().isNotEmpty() }
            assertEquals("/?device=Phone&genre=Drama", router.address.value)
            root.all("[aria-label='Remove Drama']").single().click()
            waitUntil { root.all("[aria-label='Remove Drama']").isEmpty() }
            assertEquals("/?device=Phone", router.address.value)
        }

    @Test
    fun partsOfChartsLeadToWhatIsBehindThem() =
        runTest {
            show()
            waitUntil { root.all("[data-card=genres] button").isNotEmpty() }
            root.all("[data-key=genres-Drama]").single().click()
            waitUntil { "No titles" in root.textContent.orEmpty() || "Nothing in this time" in root.textContent.orEmpty() }
            assertEquals("/?view=titles&genre=Drama", router.address.value)

            router.goBack()
            waitUntil { root.all("[data-key=hours-0-21]").isNotEmpty() }
            root.all("[data-key=hours-0-21]").single().click()
            waitUntil { root.all("[data-key=play-1]").isNotEmpty() }
            assertEquals("/?view=history&hours=1-21-1", router.address.value)
            assertTrue(root.all("[aria-label^='Remove Mondays']").isNotEmpty())
        }

    @Test
    fun focusFollowsWhatWasPressed() =
        runTest {
            show()
            waitUntil { root.all("[data-key=genres-Drama]").isNotEmpty() }
            val genre = root.all("[data-key=genres-Drama]").single()
            genre.focus()
            genre.click()
            waitUntil { root.all("[data-card=genres]").isEmpty() && document.activeElement?.tagName == "H2" }
            assertEquals("Statistics", document.activeElement?.textContent)
            router.goBack()
            waitUntil { document.activeElement?.getAttribute("data-key") == "genres-Drama" }
            assertEquals("genres-Drama", document.activeElement?.getAttribute("data-key"))
        }

    @Test
    fun chartsAreOneStopOfTheKeyboard() =
        runTest {
            show()
            waitUntil { columns().size == 12 }
            assertEquals(listOf(11), columns().indices.filter { columns()[it].tabIndex == 0 })
            columns()[11].focus()
            columns()[11].press("ArrowLeft")
            assertEquals(columns()[10], document.activeElement)
            assertEquals(listOf(10), columns().indices.filter { columns()[it].tabIndex == 0 })
            columns()[10].press("Home")
            assertEquals(columns()[0], document.activeElement)
            // There is nothing before it.
            columns()[0].press("ArrowLeft")
            assertEquals(columns()[0], document.activeElement)

            val hour = root.all("[data-key=hours-0-21]").single()
            assertEquals(0, hour.tabIndex)
            hour.focus()
            hour.press("ArrowDown")
            assertEquals("hours-1-21", document.activeElement?.getAttribute("data-key"))
        }

    @Test
    fun everyChartHasATable() =
        runTest {
            show()
            waitUntil { root.all("[data-card=hours]").isNotEmpty() }
            listOf("time" to 12, "hours" to 24, "genres" to 2).forEach { (card, rows) ->
                root.all("[data-card=$card] [aria-label='Show as table']").single().click()
                waitUntil { root.all("[data-card=$card] tbody tr").size == rows }
                assertEquals(rows, root.all("[data-card=$card] tbody tr").size)
                assertTrue(root.all("[data-card=$card] [data-mark]").isEmpty())
                root.all("[data-card=$card] [aria-label='Show as chart']").single().click()
                waitUntil { root.all("[data-card=$card] table").isEmpty() }
            }
        }

    @Test
    fun aTimeIsSelectedWithTheMouse() =
        runTest {
            show()
            waitUntil { columns().size == 12 }
            val plot = root.all("[data-card=time] .as-stats-plot").single()
            plot.style.width = "600px"
            plot.point("pointerdown", 1.5 / 12)
            plot.point("pointermove", 4.5 / 12)
            waitUntil { root.all(".as-stats-selection").isNotEmpty() }
            assertContains(
                root
                    .all(".as-stats-tip")
                    .single()
                    .textContent
                    .orEmpty(),
                "31 May 2024",
            )
            plot.point("pointerup", 4.5 / 12)
            waitUntil { router.address.value != "/" }
            assertEquals("/?time=2024-02-01_2024-05-31", router.address.value)
        }

    @Test
    fun theTimeIsMovedWithTheKeyboard() =
        runTest {
            show(address = "/?time=2024-03-01_2024-03-31")
            waitUntil { root.all("[role=slider]").size == 2 }
            val start = root.all("[role=slider]").first()
            assertEquals("1 Mar 2024", start.getAttribute("aria-valuetext"))
            start.press("ArrowRight")
            waitUntil { start.getAttribute("aria-valuetext") == "2 Mar 2024" }
            assertEquals("/?time=2024-03-02_2024-03-31", router.address.value)
            root.all("[role=slider]").last().press("ArrowRight", shift = true)
            waitUntil { "2024-04-30" in router.address.value }
            assertEquals("/?time=2024-03-02_2024-04-30", router.address.value)
        }

    @Test
    fun escapeClosesTheTimes() =
        runTest {
            show()
            waitUntil { columns().size == 12 }
            button("Time: All time").click()
            waitUntil { root.all(".as-stats-range").isNotEmpty() }
            assertEquals("All time", document.activeElement?.textContent)
            (document.activeElement as HTMLElement).press("Escape")
            waitUntil { root.all(".as-stats-range").isEmpty() }
            assertEquals("Time: All time", document.activeElement?.getAttribute("aria-label"))
            assertEquals("/", router.address.value)
        }

    @Test
    fun smallWindowsHaveTheFiltersInADialog() =
        runTest {
            show(isNarrow = true)
            waitUntil { columns().size == 12 }
            assertTrue(root.all("select").isEmpty())
            // Two hours in each cell.
            assertEquals(7 * 12, root.all(".as-stats-heat button").size)
            button("Filters").click()
            waitUntil { root.all("dialog select").isNotEmpty() }
            (root.all("dialog select[aria-label=Media]").single() as HTMLSelectElement).choose("Movies")
            waitUntil { router.address.value != "/" }
            assertEquals("/?media=movies", router.address.value)
            button("Done").click()
            waitUntil { root.all("dialog").isEmpty() }
            button("Filters · 1")
        }

    @Test
    fun theOtherDatesStartWithinTheHistory() =
        runTest {
            // It begins before the first entry, which the browser would silently refuse to send.
            show(address = "/?time=2023-06-01_2024-05-31")
            waitUntil { root.all("[aria-label^='Time: ']").isNotEmpty() }
            root.all("[aria-label^='Time: ']").first().click()
            waitUntil { root.all(".as-stats-range").isNotEmpty() }
            waitUntil { root.all(".as-stats-range input[type=date]").size == 2 }
            val dates = root.all(".as-stats-range input[type=date]").map { it as HTMLInputElement }
            assertEquals(listOf("2024-01-01", "2024-05-31"), dates.map { it.value })
            assertTrue(dates.all { it.checkValidity() })
        }

    @Test
    fun aTitleHasItsFiltersAndPerson() =
        runTest {
            val title = StatsTitle(StatsTitleRow(MetadataId("film"), StatsKind.MOVIES, "Film", amount = StatsAmount()))
            server.bodies["/api/admin/statistics/titles/film"] = json.encodeToString(title)
            show(isServer = true, address = "/?title=film&user=ann&genre=Drama&method=transcode&time=2024-03-01_2024-03-31")
            waitUntil { root.all(".as-stats-title").isNotEmpty() }
            assertContains(
                root
                    .all(".as-stats-title")
                    .single()
                    .textContent
                    .orEmpty(),
                "Ann",
            )
            assertTrue(root.all("[aria-label='Remove Drama']").isEmpty())
            assertTrue(root.all("button").none { it.textContent.orEmpty().startsWith("Compare") })
            assertTrue(root.all("button").none { it.textContent == "Show all time" })
            // Only all time isn't enough while something else is left out.
            button("Reset filters")
            root.all("[aria-label='Remove Transcoding']").single().click()
            waitUntil { root.all("[aria-label='Remove Transcoding']").isEmpty() }
            button("Show all time").click()
            waitUntil { "time=" !in router.address.value }
            assertContains(router.address.value, "user=ann")
        }

    @Test
    fun allPlaysOfATitleAreWithoutTheFilters() =
        runTest {
            val title = StatsTitle(StatsTitleRow(MetadataId("film"), StatsKind.MOVIES, "Film", amount = amount))
            server.bodies["/api/statistics/titles/film"] = json.encodeToString(title)
            show(address = "/?view=history&device=Phone&time=2024-03-01_2024-03-31")
            waitUntil { root.all("[data-key=play-1]").isNotEmpty() }
            root.all("[data-key=play-1]").single().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            button("All plays of this title").click()
            waitUntil { root.all(".as-stats-title").isNotEmpty() }
            assertEquals("/?view=history&title=film", router.address.value)
        }

    @Test
    fun whatIsEmptyCannotBeOpened() =
        runTest {
            hours = List(168) { if (it == 21) 8.hours else Duration.ZERO }
            show()
            waitUntil { root.all("[data-key=hours-0-20]").isNotEmpty() }
            val empty = root.all("[data-key=hours-0-20]").single()
            assertEquals("true", empty.getAttribute("aria-disabled"))
            empty.click()
            waitUntil { root.all(".as-stats-tip").isNotEmpty() }
            assertEquals("/", router.address.value)
            assertEquals(null, root.all("[data-key=hours-0-21]").single().getAttribute("aria-disabled"))
        }

    @Test
    fun aTimeOpenedFurtherDownIsShownFromTheTop() =
        runTest {
            highlights = StatsHighlights(
                streak = StatsStreak(12, LocalDate(2024, 3, 3), LocalDate(2024, 3, 14)),
                longestDay = StatsDay(LocalDate(2024, 5, 1), amount),
            )
            show()
            waitUntil { root.all("[data-card=highlights] button").isNotEmpty() }
            root.all("[data-card=highlights] button").first().run {
                focus()
                click()
            }
            waitUntil { "time=2024-03-03_2024-03-14" in router.address.value }
            waitUntil { document.activeElement?.tagName == "H3" }
            assertTrue(document.activeElement == root.all("[data-card=time] h3").single())
            router.goBack()
            waitUntil { document.activeElement?.closest("[data-card=highlights]") != null }
            assertTrue(document.activeElement?.closest("[data-card=highlights]") != null)
        }

    @Test
    fun entriesAreOnlyRemovedAfterAQuestion() =
        runTest {
            show(address = "/?view=history")
            waitUntil { root.all("[data-key=play-1]").isNotEmpty() }
            root.all("[data-key=play-1]").single().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(
                root
                    .all("dialog")
                    .single()
                    .textContent
                    .orEmpty(),
                "Film",
            )
            button("Remove from history").click()
            waitUntil { document.activeElement?.textContent == "Cancel" }
            assertEquals("Cancel", document.activeElement?.textContent)
            assertTrue(server.requests.none { it.startsWith("DELETE") })
            button("Remove from history").click()
            waitUntil { "DELETE /api/statistics/plays/1" in server.requests }
            assertContains(server.requests, "DELETE /api/statistics/plays/1")
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun administratorsGoFromEveryoneToAPerson() =
        runTest {
            val other = StatsPerson(UserPublic(UserId("ben"), "ben", "Ben"), StatsAmount())
            val people = StatsPeople(listOf(StatsPerson(user, amount, device = "Phone"), other), amount)
            server.bodies["/api/admin/statistics/people"] = json.encodeToString(people)
            show(isServer = true)
            waitUntil { columns().isNotEmpty() }
            assertContains(root.textContent.orEmpty(), "Music and books stay private.")
            button("People").click()
            waitUntil { root.all("[data-card=people] li").size == 2 }
            assertContains(
                root
                    .all("[data-card=people] li")
                    .first()
                    .textContent
                    .orEmpty(),
                "10 hr",
            )
            assertContains(
                root
                    .all("[data-card=people] li")
                    .last()
                    .textContent
                    .orEmpty(),
                "Never",
            )
            root.all("[data-key=user-ann]").single().click()
            waitUntil { root.all("h2").single().textContent == "Ann" }
            assertEquals("/?user=ann", router.address.value)
            assertTrue(root.all("[role=tab]").none { it.textContent == "People" || it.textContent == "Library" })
            // Nobody removes what others have played, and only the statistics of the server are asked.
            button("History").click()
            waitUntil { root.all("[data-key=play-1]").isNotEmpty() }
            root.all("[data-key=play-1]").single().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertTrue(root.all("button").none { it.textContent == "Remove from history" })
            assertTrue(server.requests.none { " /api/statistics" in it })
        }

    @Test
    fun playbackSaysWhatWasNotRecorded() =
        runTest {
            server.bodies["/api/admin/statistics/playback"] = json.encodeToString(StatsPlayback(total = amount))
            show(isServer = true, address = "/?view=playback")
            waitUntil { "Not recorded for this time" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "1 Jun 2024")

            val playback = StatsPlayback(
                total = amount,
                methods = listOf(StatsMethodAmount(StatsMethod.DIRECT, amount), StatsMethodAmount(StatsMethod.TRANSCODE, amount)),
                devices = listOf(StatsDeviceAmount("Phone", amount)),
            )
            server.bodies["/api/admin/statistics/playback"] = json.encodeToString(playback)
            button("Show since then").click()
            waitUntil { root.all("[data-card=methods]").isNotEmpty() }
            assertContains(
                root
                    .all("[data-card=methods]")
                    .single()
                    .textContent
                    .orEmpty(),
                "Transcoding 50%",
            )
            root.all("[data-key=method-TRANSCODE]").single().click()
            waitUntil { root.all("[aria-label='Remove Transcoding']").isNotEmpty() }
            assertContains(router.address.value, "view=history")
            assertContains(router.address.value, "method=transcode")
        }
}
