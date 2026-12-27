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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.HistoryEntry
import anystream.models.api.HistoryResponse
import anystream.screens.HistoryScreen
import anystream.screens.OwnStatisticsScreen
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class HistoryScreensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val now = Clock.System.now()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    private fun answer(
        vararg entries: HistoryEntry,
        next: String? = null,
    ) {
        server.bodies["/api/history"] = json.encodeToString(HistoryResponse(entries.toList(), next))
    }

    private suspend fun choose(action: String) {
        root.all("[aria-label=More]").single().click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent == action }.click()
    }

    private suspend fun answerQuestion(button: String) {
        waitUntil { root.all("dialog").isNotEmpty() }
        root.all("dialog button").single { it.textContent == button }.click()
        waitUntil { root.all("dialog").isEmpty() }
    }

    private fun entry(id: Int) = HistoryEntry(id, "Movie $id", metadataId = MetadataId("$id"), startedAt = now, watched = 5.minutes)

    @Test
    fun entriesAreOpenedLoadedAndRemoved() =
        runTest {
            answer(entry(3), entry(2).copy(metadataId = null), next = "2")
            show { HistoryScreen() }
            waitUntil { root.all("li").size == 2 }
            assertEquals(listOf("Today"), root.all("h2").map { it.textContent })
            root.all("li a").single().click()
            assertEquals(listOf("/media/3"), router.opened)

            answer(entry(1))
            root.all("button").first { it.textContent == "Load more" }.click()
            waitUntil { root.all("li").size == 3 }
            assertTrue(root.all("button").none { it.textContent == "Load more" })

            root.all("[aria-label='Remove Movie 2 from your history']").single().click()
            waitUntil { root.all("li").size == 2 }
            assertEquals(2, root.all("li").size)
            waitUntil { "DELETE /api/history/2" in server.requests }
            assertContains(server.requests, "DELETE /api/history/2")
        }

    @Test
    fun everythingIsOnlyRemovedAfterAQuestion() =
        runTest {
            answer(entry(1))
            show { HistoryScreen() }
            waitUntil { root.all("li").size == 1 }
            choose("Clear history")
            answerQuestion("Cancel")
            assertTrue(server.requests.none { it.startsWith("DELETE") })
            choose("Clear history")
            answerQuestion("Clear")
            waitUntil { "No history yet" in root.textContent.orEmpty() }
            assertContains(server.requests, "DELETE /api/history")
            assertContains(root.textContent.orEmpty(), "No history yet")
        }

    @Test
    fun whatWasListenedToIsClearedByItself() =
        runTest {
            answer(entry(1))
            server.bodies["/api/library"] = json.encodeToString(listOf(Library(LibraryId("music"), MediaKind.MUSIC, "Music")))
            server.client.library.getLibraries()
            show { HistoryScreen() }
            waitUntil { root.all("li").size == 1 }
            choose("Clear listening history")
            answerQuestion("Clear")
            waitUntil { "Your listening history is cleared." in document.body!!.textContent.orEmpty() }
            assertContains(document.body!!.textContent.orEmpty(), "Your listening history is cleared.")
            assertEquals(listOf("DELETE /api/music/listens"), server.requests.filter { it.startsWith("DELETE") })
            assertContains(root.textContent.orEmpty(), "Movie 1")
        }

    @Test
    fun theStatisticsAreOnePageFurther() =
        runTest {
            answer()
            show { HistoryScreen() }
            root.all("a").single { it.textContent == "Statistics" }.click()
            assertEquals(listOf("/history/stats"), router.opened)
        }

    @Test
    fun theStatisticsLeadBackToTheHistory() =
        runTest {
            show { OwnStatisticsScreen() }
            waitUntil { root.all(".as-back-link").isNotEmpty() }
            assertEquals("/history", root.all(".as-back-link").single().getAttribute("href"))
        }
}
