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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.api.HomeLayout
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.presentation.home.HomeRowChoice
import anystream.presentation.home.RECENTLY_ADDED_ROW
import anystream.presentation.home.kindLabel
import anystream.presentation.home.move
import anystream.presentation.home.toChoices
import anystream.presentation.home.toRows
import anystream.presentation.home.withDefaults
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val LAYOUT = "/api/home/layout"

class HomeScreenSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val usualRows = HomeRowType.entries.map { HomeRow(it.id, it.title) }
    private val shownRows = usualRows.withDefaults().toChoices()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private suspend fun open(rows: List<HomeRow>?) {
        if (rows != null) server.bodies[LAYOUT] = json.encodeToString(HomeLayout(rows))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { HomeScreenSection() } }
        waitUntil { root.querySelector("[role=status][aria-label=Loading]") == null }
        settle()
    }

    private fun titles() = root.all(".as-setting-label").map { it.textContent.orEmpty() }

    private fun changes() = server.changes.map { json.decodeFromString<HomeLayout>(it).rows }

    private fun reset() = root.all(".as-home-rows-reset").single() as HTMLButtonElement

    @Test
    fun aRowIsMovedAndKeepsTheFocus() =
        runTest {
            open(usualRows)
            assertEquals(shownRows.map(HomeRowChoice::title), titles())
            assertTrue(reset().disabled)
            val label = "Move ${shownRows[1].title} up"
            root.all("[aria-label='$label']").single().click()
            settle()
            val moved = shownRows.move(1, -1)
            assertEquals(moved.map(HomeRowChoice::title), titles())
            assertEquals(label, document.activeElement?.getAttribute("aria-label"))
            assertEquals(listOf(moved.toRows()), changes())

            // It can't go any further.
            root.all("[aria-label='$label']").single().click()
            settle()
            assertEquals(listOf(moved.toRows()), changes())
        }

    @Test
    fun rowsAreHiddenUntilTheUsualOnesAreRestored() =
        runTest {
            val rows = shownRows.move(1, -1)
            open(rows.toRows())
            root.all("input[role=switch]").first().click()
            settle()
            val hidden = rows.mapIndexed { index, row -> if (index == 0) row.withShown(false) else row }
            assertEquals(hidden.toRows(), changes().single())
            reset().click()
            settle()
            assertEquals(usualRows, changes().last())
            assertEquals(shownRows.map(HomeRowChoice::title), titles())
        }

    @Test
    fun theKindsOfNewTitlesAreChosenBelowTheirRow() =
        runTest {
            open(usualRows)
            val recent = shownRows.single { it.id == RECENTLY_ADDED_ROW }
            assertEquals(recent.rows.map { it.kindLabel }, root.all(".as-chip").map { it.textContent.orEmpty() })
            root.all(".as-chip").first().click()
            settle()
            val changed = shownRows.map { if (it == recent) it.withToggled(it.rows.first()) else it }
            assertEquals(changed.toRows(), changes().single())
            assertEquals("false", root.all(".as-chip").first().getAttribute("aria-pressed"))
        }

    @Test
    fun onlyRowsThatWereAddedCanBeRemoved() =
        runTest {
            val added = HomeRow("collection:kids", "Kids")
            open(listOf(added) + usualRows)
            val others = titles() - added.title
            root.all("[aria-label^='Remove ']").single().click()
            waitUntil { titles() == others }
            settle()
            assertEquals(others, titles())
            assertEquals("Move ${others.first()} up", document.activeElement?.getAttribute("aria-label"))
            assertEquals(
                listOf("DELETE /api/home/rows/collection:kids", "PUT $LAYOUT"),
                server.requests.filterNot { it.startsWith("GET") },
            )
        }

    @Test
    fun aRefusedChangeIsUndone() =
        runTest {
            open(usualRows)
            server.refused = setOf(LAYOUT)
            root.all("[aria-label='Move ${shownRows[1].title} up']").single().click()
            waitUntil { "Couldn't save your home screen" in root.textContent.orEmpty() }
            assertTrue("Couldn't save your home screen" in root.textContent.orEmpty())
            assertEquals(shownRows.map(HomeRowChoice::title), titles())
        }

    @Test
    fun loadingIsTriedAgain() =
        runTest {
            open(null)
            server.bodies[LAYOUT] = json.encodeToString(HomeLayout(usualRows))
            root.all("[role=alert] button").single().click()
            waitUntil { titles().isNotEmpty() }
            assertEquals(shownRows.map(HomeRowChoice::title), titles())
        }
}
