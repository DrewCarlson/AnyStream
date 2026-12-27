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
package anystream.screens.settings

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.StatsAmount
import anystream.models.api.StatsKind
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTop
import anystream.screens.settings.sections.PersonalStatsSection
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
import kotlin.time.Duration.Companion.hours

class PersonalStatsSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null
    private val first = LocalDate(2025, 1, 1)
    private val film = StatsTitleRow(MetadataId("film"), StatsKind.MOVIES, "Film", amount = StatsAmount(3.hours, 2, 1))

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show() {
        composition = renderComposable(root) { FakeApp(server.client, router) { PersonalStatsSection() } }
    }

    private fun answer(overview: StatsOverview) {
        server.bodies["/api/statistics/options"] = json.encodeToString(StatsOptions(first, listOf(2025), listOf(StatsKind.MOVIES)))
        server.bodies["/api/statistics/overview"] = json.encodeToString(overview)
    }

    private fun button(name: String) = root.all("button").first { it.textContent == name || it.getAttribute("aria-label") == name }

    @Test
    fun titlesAreOpenedAndAYearIsChosen() =
        runTest {
            val gone = film.copy(id = MetadataId("gone"), title = "Gone", exists = false)
            val top = listOf(StatsTop(StatsKind.MOVIES, listOf(film, gone)))
            answer(StatsOverview(first, first, total = StatsAmount(28.hours, 9, 2), top = top))
            server.bodies["/api/statistics/titles/film"] = json.encodeToString(StatsTitle(film, total = film.amount))
            server.bodies["/api/statistics/plays"] = "{}"
            show()
            waitUntil { root.all("[data-card=top] li").size == 2 }
            assertContains(root.textContent.orEmpty(), "Only you can see this page.")
            assertContains(
                root
                    .all("[data-card=time]")
                    .single()
                    .textContent
                    .orEmpty(),
                "28 hr",
            )

            root.all("[data-card=top] li button").first().click()
            waitUntil { root.all("h2").single().textContent == "Film" }
            assertEquals("/?title=film", router.opened.last())
            assertEquals("/media/film", root.all("a").single { "Open title" in it.textContent.orEmpty() }.getAttribute("href"))
            button("Back to statistics").click()
            waitUntil { root.all("[data-card=top]").isNotEmpty() }

            server.bodies.remove("/api/statistics/overview")
            button("Time: All time").click()
            waitUntil { root.all(".as-stats-range").isNotEmpty() }
            button("Last 30 days").click()
            // Never the numbers of another time.
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            assertTrue(root.all("[data-card]").isEmpty())
            assertContains(root.textContent.orEmpty(), "Try again")
        }

    @Test
    fun withoutAnythingPlayedItOnlySaysSo() =
        runTest {
            server.bodies["/api/statistics/options"] = json.encodeToString(StatsOptions())
            show()
            waitUntil { "No history yet" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "No history yet")
            assertTrue(root.all("[role=tab], select, .as-stats-control").isEmpty())
            button("Browse movies").click()
            assertEquals("/home", router.opened.last())
        }

    @Test
    fun aTimeWithoutAnythingLeadsBackToEverything() =
        runTest {
            answer(StatsOverview(first, first))
            show()
            waitUntil { "Nothing in this time fits" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Nothing in this time fits")
            // Filters can still be changed.
            assertTrue(root.all("[role=tab]").isNotEmpty())
            button("Reset filters")
        }

    @Test
    fun olderServersNeedAnUpdate() =
        runTest {
            server.unknown = setOf("/api/statistics/options")
            show()
            waitUntil { "Update your server" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Update your server to see these statistics.")
        }
}
