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
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.HistoryEntry
import anystream.models.api.HistoryResponse
import anystream.models.api.PlaybackStats
import anystream.models.api.TitlePlaybackStats
import anystream.models.api.UserPlaybackStats
import anystream.screens.settings.sections.HistorySection
import anystream.screens.settings.sections.PlaybackStatistics
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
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
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class HistoryScreensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val now = Clock.System.now()
    private var composition: Composition? = null
    private val confirm = window.asDynamic().confirm

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        window.asDynamic().confirm = confirm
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

    private fun entry(id: Int) = HistoryEntry(id, "Movie $id", metadataId = MetadataId("$id"), startedAt = now, watched = 5.minutes)

    @Test
    fun entriesAreOpenedLoadedAndRemoved() =
        runTest {
            answer(entry(3), entry(2).copy(metadataId = null), next = "2")
            show { HistorySection() }
            waitUntil { root.all("li").size == 2 }
            assertEquals(listOf("Today"), root.all("h3").map { it.textContent })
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
            show { HistorySection() }
            waitUntil { root.all("li").size == 1 }
            val clear = root.all("button").first { it.textContent == "Clear history" }
            window.asDynamic().confirm = { _: String -> false }
            clear.click()
            assertTrue(server.requests.none { it.startsWith("DELETE") })
            window.asDynamic().confirm = { _: String -> true }
            clear.click()
            waitUntil { root.all("li").isEmpty() }
            assertContains(server.requests, "DELETE /api/history")
            assertContains(root.textContent.orEmpty(), "There is nothing yet.")
        }

    @Test
    fun administratorsSeeTheStatisticsOfAPeriod() =
        runTest {
            val stats = PlaybackStats(
                plays = 3,
                watched = 2.hours,
                users = listOf(UserPlaybackStats(UserPublic(UserId("ann"), "ann", "Ann"), 3, 2.hours, now)),
                titles = listOf(TitlePlaybackStats("Show", isShow = true, plays = 3, users = 1, watched = 2.hours)),
            )
            server.bodies["/api/admin/playback-stats"] = json.encodeToString(stats)
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            show { PlaybackStatistics() }
            waitUntil { root.all("table").size == 2 }
            val (users, titles) = root.all("tbody tr").map { row -> row.all("td").map { it.textContent } }
            assertEquals(listOf("Ann", "2 hr", "3"), users.take(3))
            assertEquals(listOf("Show", "2 hr", "3", "1"), titles)

            server.bodies.remove("/api/admin/playback-stats")
            val period = root.all("select").single() as HTMLSelectElement
            period.value = "7"
            period.dispatchEvent(Event("change", js("({ bubbles: true })")))
            // Never the numbers of another time.
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            assertTrue(root.all("table").isEmpty())
        }

    @Test
    fun otherUsersDoNotRequestStatistics() =
        runTest {
            server.session.writePermissions(setOf(Permission.ViewCollection))
            show { PlaybackStatistics() }
            settle()
            assertTrue(server.requests.none { "playback-stats" in it })
            assertTrue(root.all("select").isEmpty())
        }
}
