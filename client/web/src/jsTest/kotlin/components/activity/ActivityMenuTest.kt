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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.components.LocalMobileNavigation
import anystream.components.MobileNavigationState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import anystream.presentation.server.ActivityMenuText
import anystream.presentation.server.menuText
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private val NOW = Clock.System.now()
private val SCAN = ActivityTask(
    id = "scan:movies",
    kind = ActivityKind.SCAN,
    state = ActivityState.RUNNING,
    libraryName = "Movies",
    done = 384,
    total = 1284,
    canCancel = true,
    startedAt = NOW,
)
private val PREVIEWS = ActivityTask(
    id = "previews",
    kind = ActivityKind.PREVIEWS,
    state = ActivityState.RUNNING,
    done = 600,
    total = 1000,
    current = listOf("Copper Moth", "Inland Tide"),
    secondsLeft = 10_800,
    startedAt = NOW,
)

class ActivityMenuTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val navigation = MobileNavigationState().apply { mobile = false }
    private var snapshot by mutableStateOf(ActivitySnapshot(1))
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        first: ActivitySnapshot,
        isExpanded: Boolean = true,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            snapshot = first
            composition = renderComposable(root) {
                FakeApp(server.client, router) {
                    CompositionLocalProvider(LocalMobileNavigation provides navigation) { ActivityMenuRow(snapshot, isExpanded) }
                }
            }
            settle()
            block()
        }

    private val rows get() = root.all(".as-activity-row")
    private val panels get() = root.all("[role=dialog]")

    private fun button(label: String) = root.all("button").first { (it.getAttribute("aria-label") ?: it.textContent) == label }

    private fun text(
        vararg tasks: ActivityTask,
        problems: Int = 0,
    ) = ActivitySnapshot(1, tasks.toList(), problems).menuText(hasNewProblems = problems > 0) { "14:32" }

    @Test
    fun theRowTellsTheMostImportant() {
        assertNull(text())
        assertEquals(ActivityMenuText("Scanning Movies", "384 of 1,284 files", progress = SCAN.progress), text(SCAN))
        assertEquals(ActivityMenuText("Preview thumbnails", "400 videos left", progress = PREVIEWS.progress), text(PREVIEWS))
        assertEquals(ActivityMenuText("2 tasks running", "Scanning Movies · 29%", progress = SCAN.progress), text(PREVIEWS, SCAN))

        val waiting = PREVIEWS.copy(state = ActivityState.WAITING, waiting = ActivityWaitingReason.TRANSCODING)
        val alsoWaiting = waiting.copy(id = "markers", kind = ActivityKind.MARKERS)
        assertEquals("Scanning Movies", text(waiting, SCAN)?.title)
        assertEquals("2 tasks waiting", text(waiting, alsoWaiting)?.title)
        assertEquals("Paused while a stream is transcoding", text(waiting)?.detail)
        assertEquals("Done", text(SCAN.copy(state = ActivityState.DONE))?.detail)
    }

    @Test
    fun problemsDoNotHideTheProgress() {
        assertEquals("31 files need attention", text(problems = 31)?.title)
        val text = text(SCAN, problems = 31)
        assertEquals("Scanning Movies", text?.title)
        assertEquals("31 files need attention", text?.problems)
        assertEquals("Activity: Scanning Movies, 31 files need attention", text?.label)
        assertEquals("Activity: 31 files need attention", text(problems = 31)?.label)
    }

    @Test
    fun nothingIsShownWhileTheServerIsIdle() =
        check(ActivitySnapshot(1)) {
            assertEquals(0, rows.size)
            snapshot = ActivitySnapshot(2, listOf(PREVIEWS))
            waitUntil { rows.isNotEmpty() }
            assertContains(rows.single().textContent.orEmpty(), "400 videos left")
        }

    @Test
    fun problemsAreOnlyNewUntilTheirPageWasOpened() =
        check(ActivitySnapshot(1, attentionCount = 2, attentionAt = NOW + 1.days)) {
            assertContains(rows.single().textContent.orEmpty(), "2 files need attention")
            SeenProblems.markSeen(snapshot)
            waitUntil { rows.isEmpty() }
            assertEquals(0, rows.size)
            snapshot = ActivitySnapshot(2, attentionCount = 3, attentionAt = NOW + 2.days)
            waitUntil { rows.isNotEmpty() }
            assertContains(rows.single().textContent.orEmpty(), "3 files need attention")
        }

    @Test
    fun thePanelIsUsedWithTheKeyboard() =
        check(ActivitySnapshot(1, listOf(SCAN, PREVIEWS))) {
            assertEquals("false", rows.single().getAttribute("aria-expanded"))
            rows.single().click()
            waitUntil { panels.isNotEmpty() }
            assertEquals(panels.single(), document.activeElement)
            assertEquals("true", rows.single().getAttribute("aria-expanded"))

            assertFalse("Copper Moth" in root.textContent.orEmpty())
            button("Creating preview thumbnails").click()
            waitUntil { "Copper Moth" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Inland Tide")
            assertContains(root.textContent.orEmpty(), "400 videos left · About 3 hours")

            document.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "Escape")))
            waitUntil { panels.isEmpty() }
            assertEquals(0, panels.size)
            assertEquals(rows.single(), document.activeElement)
        }

    @Test
    fun thePanelStaysWhenEverythingIsDone() =
        check(ActivitySnapshot(1, listOf(PREVIEWS))) {
            rows.single().click()
            waitUntil { panels.isNotEmpty() }
            snapshot = ActivitySnapshot(2)
            waitUntil { "Everything is up to date" in root.textContent.orEmpty() }
            assertContains(panels.single().textContent.orEmpty(), "Everything is up to date")
            button("Close").click()
            waitUntil { rows.isEmpty() }
            assertEquals(0, rows.size)
        }

    @Test
    fun thePanelLeadsToThePage() =
        check(ActivitySnapshot(1, listOf(PREVIEWS))) {
            rows.single().click()
            waitUntil { panels.isNotEmpty() }
            root.all("a").first { it.textContent == "Show all activity" }.click()
            waitUntil { panels.isEmpty() }
            assertEquals(listOf(ACTIVITY_PAGE), router.opened)
            assertEquals(0, panels.size)
        }

    @Test
    fun scansAreCancelled() =
        check(ActivitySnapshot(1, listOf(SCAN))) {
            rows.single().click()
            waitUntil { panels.isNotEmpty() }
            button("Cancel: Scanning Movies").click()
            waitUntil { server.requests.any { it.startsWith("POST") } }
            assertEquals(1, server.requests.count { it.startsWith("POST /api/activity/tasks/scan") && it.endsWith("/cancel") })
        }

    @Test
    fun theCollapsedMenuHasARing() =
        check(ActivitySnapshot(1, listOf(SCAN)), isExpanded = false) {
            assertEquals("", rows.single().textContent)
            assertEquals("Activity: Scanning Movies", rows.single().getAttribute("aria-label"))
            assertEquals(1, root.all(".as-activity-ring").size)
        }

    @Test
    fun phonesOpenThePage(): TestResult {
        navigation.mobile = true
        navigation.open = true
        return check(ActivitySnapshot(1, listOf(SCAN))) {
            rows.single().click()
            assertEquals(listOf(ACTIVITY_PAGE), router.opened)
            assertFalse(navigation.open)
            assertEquals(0, panels.size)
        }
    }
}
