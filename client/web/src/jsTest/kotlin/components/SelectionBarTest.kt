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
package anystream.components

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.AutomationMode
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Permission
import anystream.models.UserMediaState
import anystream.models.api.AutomationInfo
import anystream.models.api.BulkAction
import anystream.models.api.BulkActionBody
import anystream.models.api.BulkActionResponse
import anystream.models.api.MonitoringPreview
import anystream.models.api.UpdateMonitoringBody
import anystream.settle
import anystream.state.Selection
import anystream.state.WatchStates
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectionBarTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val ids = List(4) { MetadataId("title-$it") }
    private val selection = Selection()
    private val states = WatchStates(MainScope(), { _, _ -> }, {}, {}, {}).apply { update(ids.associateWith { UserMediaState() }) }
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private suspend fun render(
        hasMovies: Boolean = false,
        hasShows: Boolean = false,
    ) {
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) {
                ids.forEach { id ->
                    SelectableCard(id, id.value, selection, order = { ids }) {
                        Button({ classes("play") }) { Text(id.value) }
                    }
                }
                SelectionBar(selection, ids, total = 10, states, hasMovies, hasShows)
            }
        }
        settle()
    }

    private fun answer(response: BulkActionResponse) {
        server.answers["POST /api/media/bulk"] = json.encodeToString(response)
    }

    private fun sent() = json.decodeFromString<BulkActionBody>(server.changes.last())

    private fun button(label: String) = root.all("button").single { it.getAttribute("aria-label") == label }

    private suspend fun chooseMore(label: String) {
        button("More").click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent == label }.click()
    }

    @Test
    fun severalMoviesAreMonitoredAfterAQuestion() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            server.bodies["/api/automation"] = json.encodeToString(AutomationInfo(AutomationMode.ON))
            server.results["/api/wanted/monitoring/preview"] =
                json.encodeToString(MonitoringPreview(missingCount = 2, upgradeCount = 1, missingBytes = 16_500_000_000))
            server.results["/api/wanted/monitoring"] = ""
            selection.selectAll(ids.take(3))
            render(hasMovies = true)
            chooseMore("Monitor")
            waitUntil { "are missing" in root.textContent.orEmpty() }
            val dialog = root.all("dialog").single()
            assertContains(dialog.textContent.orEmpty(), "Monitor 3 movies?")
            assertContains(dialog.textContent.orEmpty(), "2 are missing, about 16.5 GB.")
            assertContains(dialog.textContent.orEmpty(), "1 could get a better file.")
            waitUntil { "as soon as they are found" in dialog.textContent.orEmpty() }
            assertContains(dialog.textContent.orEmpty(), "Good releases are downloaded as soon as they are found")
            assertFalse(selection.ids.isEmpty())
            root.all("dialog button").single { it.textContent == "Monitor" }.click()
            waitUntil { selection.ids.isEmpty() }
            val body = json.decodeFromString<UpdateMonitoringBody>(server.changes.last())
            assertEquals(ids.take(3), body.metadataIds)
            assertEquals(true, body.isMonitored)
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun severalShowsAreMonitoredAfterChoosingTheirEpisodes() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            server.bodies["/api/automation"] = json.encodeToString(AutomationInfo(AutomationMode.ON))
            server.results["/api/wanted/monitoring/preview"] =
                json.encodeToString(MonitoringPreview(missingCount = 20, missingBytes = 30_000_000_000))
            server.results["/api/wanted/monitoring"] = ""
            selection.selectAll(ids.take(3))
            render(hasShows = true)
            chooseMore("Monitor")
            waitUntil { "20 episodes have aired" in root.textContent.orEmpty() }
            assertContains(
                root
                    .all("dialog")
                    .single()
                    .textContent
                    .orEmpty(),
                "Monitored episodes of 3 shows",
            )
            root.all("dialog button").single { it.textContent == "Save" }.click()
            waitUntil { selection.ids.isEmpty() }
            val body = json.decodeFromString<UpdateMonitoringBody>(server.changes.last())
            assertEquals(ids.take(3), body.metadataIds)
            assertEquals(MonitoringRule.ALL, body.rule)
            assertEquals(true, body.isMonitored)
            assertEquals(false, body.includesMissing)
        }

    @Test
    fun severalShowsCanBeTurnedOffThere() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            server.bodies["/api/automation"] = json.encodeToString(AutomationInfo(AutomationMode.ON))
            server.results["/api/wanted/monitoring/preview"] = json.encodeToString(MonitoringPreview())
            server.results["/api/wanted/monitoring"] = ""
            selection.selectAll(ids.take(3))
            render(hasShows = true)
            chooseMore("Monitor")
            waitUntil { root.all("dialog").isNotEmpty() }
            val select = root.all("dialog select").first().unsafeCast<HTMLSelectElement>()
            select.selectedIndex = root.all("dialog select option").indexOfFirst { it.textContent == "None" }
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            settle()
            root.all("dialog button").single { it.textContent == "Save" }.click()
            waitUntil { selection.ids.isEmpty() }
            assertEquals(false, json.decodeFromString<UpdateMonitoringBody>(server.changes.last()).isMonitored)
            assertContains(root.textContent.orEmpty(), "Stopped monitoring 3 shows")
        }

    private fun bar() = root.querySelector(".as-selection-bar")

    @Test
    fun cardsAreChosenInsteadOfOpened() =
        runTest {
            render()
            assertEquals(null, bar())
            assertEquals(emptyList(), root.all("[role=checkbox]"))
            root.all(".play").first().focus()
            selection.toggle(ids[0])
            settle()
            assertEquals(4, root.all("[inert]").size)
            val cards = root.all("[role=checkbox]")
            assertEquals(cards[0], document.activeElement)

            cards[2].dispatchEvent(MouseEvent("click", MouseEventInit(shiftKey = true, bubbles = true, cancelable = true)))
            settle()
            assertEquals(ids.take(3).toSet(), selection.ids)
            assertEquals(listOf("true", "true", "true", "false"), cards.map { it.getAttribute("aria-checked") })
            assertEquals("3 selected", bar()!!.querySelector("[role=status]")!!.textContent)

            root.all("button").single { it.textContent == "Select the 4 loaded" }.click()
            settle()
            assertEquals(ids.toSet(), selection.ids)
            assertFalse("loaded" in bar()!!.textContent!!)
        }

    @Test
    fun marksAsWatchedAndUndoesWhatFailed() =
        runTest {
            answer(BulkActionResponse(1, failed = listOf(ids[1])))
            selection.selectAll(ids.take(2))
            render()
            button("Mark as watched").click()
            assertTrue(ids.take(2).all { states[it]!!.isWatched })
            waitUntil { !states[ids[1]]!!.isWatched }
            assertEquals(BulkActionBody(ids.take(2), BulkAction.WATCHED), sent())
            assertTrue(states[ids[0]]!!.isWatched)
            assertFalse(states[ids[1]]!!.isWatched)
            waitUntil { bar() == null }
            assertEquals(null, bar())
            assertTrue("Marked 1 title as watched" in root.textContent!!)
        }

    @Test
    fun tellsWhatCouldNotBeAdded() =
        runTest {
            answer(BulkActionResponse(1, notFound = listOf(ids[1])))
            selection.selectAll(ids.take(2))
            render()
            button("Add to watchlist").click()
            waitUntil { "Couldn't" in root.textContent!! }
            assertEquals(BulkActionBody(ids.take(2), BulkAction.ADD_TO_WATCHLIST), sent())
            assertTrue("Added 1 title to your watchlist" in root.textContent!!)
            assertTrue("Couldn't add 1 title to your watchlist" in root.textContent!!)
        }

    @Test
    fun addsToAChosenPlaylist() =
        runTest {
            server.bodies["/api/playlists"] = """[{"id":"list","name":"Weekend","size":1}]"""
            answer(BulkActionResponse(1))
            selection.toggle(ids[0])
            render()
            button("Add to playlist").click()
            waitUntil { root.all(".as-playlist-choice").isNotEmpty() }
            root.all(".as-playlist-choice").first().click()
            waitUntil { "Added" in root.textContent!! }
            assertEquals(BulkActionBody(ids.take(1), BulkAction.ADD_TO_PLAYLIST, "list"), sent())
            assertTrue("Added 1 title to Weekend" in root.textContent!!)
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun onlyManagersChangeTheLibrary() =
        runTest {
            answer(BulkActionResponse(1))
            selection.toggle(ids[0])
            render()
            button("More").click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            assertEquals(listOf("Mark as unwatched", "Remove from watchlist"), root.all("[role=menuitem]").map { it.textContent })
            button("More").click()
            waitUntil { root.all("[role=menuitem]").isEmpty() }

            server.session.writePermissions(setOf(Permission.ManageCollection))
            settle()
            chooseMore("Refresh metadata")
            waitUntil { server.changes.isNotEmpty() }
            assertEquals(BulkActionBody(ids.take(1), BulkAction.REFRESH_METADATA), sent())
        }

    @Test
    fun escapeClosesTheMenuFirst() =
        runTest {
            selection.toggle(ids[0])
            render()

            fun pressEscape() = document.body!!.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "Escape", bubbles = true)))
            button("More").click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            settle()
            pressEscape()
            settle()
            assertTrue(root.all("[role=menuitem]").isEmpty())
            assertTrue(selection.isActive)
            pressEscape()
            assertFalse(selection.isActive)
        }
}
