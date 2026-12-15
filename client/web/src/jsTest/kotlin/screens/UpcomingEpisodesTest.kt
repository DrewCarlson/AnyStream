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
package anystream.screens

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.CalendarFeedResponse
import anystream.models.api.UpcomingEpisode
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val CALENDAR = "/api/new-episodes/calendar"

class UpcomingEpisodesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(upcoming: List<UpcomingEpisode> = emptyList()) {
        composition = renderComposable(root) {
            FakeApp(server.client, router) { NewEpisodesScreen(NewEpisodesScreenModel(emptyList(), upcoming)) }
        }
    }

    private val buttons get() = root.all("button").map { it.textContent }

    private fun click(text: String) = root.all("button").first { it.textContent == text }.click()

    @Test
    fun upcomingEpisodesLeadToTheirPage() =
        runTest {
            show(listOf(UpcomingEpisode(MetadataId("e1"), "Pilot", MetadataId("show"), "Show", 1, 1, LocalDate(2020, 1, 5))))
            waitUntil { root.all("li").size == 1 }
            assertContains(root.all("h3").map { it.textContent }, "Jan 5, 2020")
            root.all("li a").single().click()
            assertEquals(listOf("/media/e1"), router.opened)
            // The server is too old for a calendar.
            waitUntil { "GET $CALENDAR" in server.requests }
            assertTrue("Create a link" !in buttons)
        }

    @Test
    fun theCalendarIsTurnedOnAndOff() =
        runTest {
            server.bodies[CALENDAR] = json.encodeToString(CalendarFeedResponse())
            show()
            waitUntil { "Create a link" in buttons }
            server.answers["POST $CALENDAR"] = json.encodeToString(CalendarFeedResponse("/api/calendar/a.ics"))
            click("Create a link")
            waitUntil { "Copy link" in buttons }
            click("Remove link")
            waitUntil { "Create a link" in buttons }
            assertContains(server.requests, "DELETE $CALENDAR")
        }
}
