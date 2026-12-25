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
package anystream.screens.settings

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.PersonalStats
import anystream.models.api.TitleStats
import anystream.screens.settings.sections.PersonalStatsSection
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class PersonalStatsSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show() {
        composition = renderComposable(root) { FakeApp(server.client, router) { PersonalStatsSection() } }
    }

    @Test
    fun titlesAreOpenedAndAYearIsChosen() =
        runTest {
            val stats = PersonalStats(
                watched = 28.hours,
                topMovies = listOf(TitleStats("Film", MetadataId("film"), 3.hours), TitleStats("Gone", null, 1.hours)),
                years = listOf(2025),
            )
            server.bodies["/api/history/stats"] = json.encodeToString(stats)
            show()
            waitUntil { root.all("li").size == 2 }
            assertContains(root.textContent.orEmpty(), "1 day, 4 hours")
            assertEquals(listOf("Top movies"), root.all("h3").map { it.textContent })
            root.all("li a").single().click()
            assertEquals(listOf("/media/film"), router.opened)

            server.bodies.remove("/api/history/stats")
            val period = root.all("select").single() as HTMLSelectElement
            assertEquals(listOf("Last 30 days", "2025"), root.all("option").map { it.textContent })
            period.value = "2025"
            period.dispatchEvent(Event("change", js("({ bubbles: true })")))
            // Never the numbers of another time.
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            assertTrue(root.all("li").isEmpty())
            assertContains(root.textContent.orEmpty(), "Try again")
        }

    @Test
    fun aTimeWithoutAnythingSaysSo() =
        runTest {
            server.bodies["/api/history/stats"] = json.encodeToString(PersonalStats())
            show()
            waitUntil { "You didn't watch anything" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "You didn't watch anything during this period.")
        }
}
