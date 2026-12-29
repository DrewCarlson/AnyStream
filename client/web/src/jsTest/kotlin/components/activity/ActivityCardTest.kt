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
package anystream.components.activity

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Permission
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.settle
import anystream.waitUntil
import io.ktor.websocket.Frame
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

private const val HISTORY = "/api/activity/history"

class ActivityCardTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null
    private val now = Clock.System.now()
    private val scan = ActivityTask(
        id = "scan:movies",
        kind = ActivityKind.SCAN,
        state = ActivityState.RUNNING,
        libraryName = "Movies",
        done = 384,
        total = 1284,
        startedAt = now,
    )

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        snapshot: ActivitySnapshot,
        permission: Permission = Permission.ConfigureSystem,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.session.writePermissions(setOf(permission))
            val entry = ActivityHistoryEntry(
                id = 1,
                kind = ActivityKind.SCAN,
                libraryName = "Shows",
                result = ActivityResult.DONE,
                added = 12,
                startedAt = now - 3.hours,
                finishedAt = now - 2.hours,
            )
            server.bodies[HISTORY] = json.encodeToString(ActivityHistoryPage(listOf(entry)))
            server.onNotifications = {
                incoming.send(Frame.Text(json.encodeToString(NotificationBatch(listOf(Notification.ActivityChanged(snapshot))))))
            }
            server.client.notifications.start()
            composition = renderComposable(root) { FakeApp(server.client, router) { ActivityCard() } }
            waitUntil { root.all(".as-activity-card").isNotEmpty() }
            settle()
            block()
        }

    private fun text() = root.textContent.orEmpty()

    @Test
    fun theFirstTasksAreShownWithTheirProgress() =
        check(
            ActivitySnapshot(1, (1..3).map { scan.copy(id = "$it", state = ActivityState.WAITING) } + scan.copy(current = listOf("Dune"))),
        ) {
            assertContains(text(), "1 running · 3 waiting")
            assertContains(text(), "384 of 1,284 files")
            assertContains(text(), "29%")
            assertContains(text(), "1 more waiting")
            assertEquals(1, root.all(".as-activity-bar").size)
            assertContains(text(), "Dune")
            root.all("a").first { it.getAttribute("aria-label") == "Show all activity" }.click()
            root.all("a").first { "384 of" in it.textContent.orEmpty() }.click()
            assertEquals(listOf(ACTIVITY_PAGE, "$ACTIVITY_PAGE?task=scan%3Amovies"), router.opened)
        }

    @Test
    fun itTellsWhatWasDoneLastWhileNothingIsToDo() =
        check(ActivitySnapshot(1)) {
            waitUntil { "Last finished" in text() }
            assertContains(text(), "Up to date")
            assertContains(text(), "Scanned Shows · 12 added")
            assertContains(text(), "2 hours ago")
        }

    @Test
    fun filesThatNeedAttentionAreReviewed() =
        check(ActivitySnapshot(1, attentionCount = 14), Permission.ManageCollection) {
            assertContains(text(), "14 files need attention")
            assertFalse("Up to date" in text())
            root.all("a").first { "Review" in it.textContent.orEmpty() }.click()
            assertEquals(listOf(ACTIVITY_PAGE), router.opened)
            // Only those who configure the server see the history.
            assertFalse("GET $HISTORY" in server.requests)
        }
}
