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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityItemsResponse
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityResult
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupResult
import anystream.models.api.ProblemGroupView
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val NOW_PATH = "/api/activity/now"
private const val HISTORY = "/api/activity/history"
private const val GROUPS = "/api/activity/problems/groups"
private const val FAILURES = "/api/activity/failures/PREVIEWS"

class ActivitySectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val now = Clock.System.now()
    private val previews = ActivityTask(
        id = "previews",
        kind = ActivityKind.PREVIEWS,
        state = ActivityState.RUNNING,
        done = 1,
        total = 5,
        startedAt = now,
    )
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        snapshot: ActivitySnapshot? = ActivitySnapshot(1),
        permission: Permission = Permission.ConfigureSystem,
        entries: List<ActivityHistoryEntry> = emptyList(),
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.session.writePermissions(setOf(permission))
            if (snapshot != null) server.bodies[NOW_PATH] = json.encodeToString(snapshot)
            server.bodies[HISTORY] = json.encodeToString(ActivityHistoryPage(entries))
            composition = renderComposable(root) { FakeApp(server.client, router) { ActivitySection() } }
            waitUntil { root.all("[aria-label=Loading]").isEmpty() }
            settle()
            block()
        }

    private fun text() = root.textContent.orEmpty()

    private fun headings() = root.all("h2").map { it.textContent.orEmpty() }

    private fun button(label: String) =
        document.body!!.all("button").firstOrNull { (it.getAttribute("aria-label") ?: it.textContent) == label }

    private fun entry(
        id: Long,
        failed: Int = 0,
    ) = ActivityHistoryEntry(
        id = id,
        kind = if (failed > 0) ActivityKind.PREVIEWS else ActivityKind.SCAN,
        libraryName = "Library $id",
        result = ActivityResult.DONE,
        added = if (failed > 0) 0 else 12,
        failed = failed,
        startedAt = now,
        finishedAt = now,
    )

    @Test
    fun anIdleServerTakesOneLine() =
        check {
            assertContains(text(), "Everything is up to date")
            assertEquals(emptyList(), headings())
        }

    @Test
    fun tasksAreSeparatedByWhetherTheyWait() =
        check(
            ActivitySnapshot(
                revision = 1,
                tasks = listOf(
                    previews,
                    previews.copy(
                        id = "metadata",
                        kind = ActivityKind.METADATA,
                        state = ActivityState.WAITING,
                        waiting = ActivityWaitingReason.PROVIDER,
                        canRetry = true,
                    ),
                ),
            ),
        ) {
            assertEquals(listOf("Running", "Waiting"), headings())
            assertContains(text(), "4 videos left")
            assertContains(text(), "The metadata provider isn't responding")
            assertFalse("up to date" in text())
            assertNotNull(button("Try now: Refreshing metadata")).click()
            waitUntil { "POST /api/activity/tasks/metadata/retry" in server.requests }
            assertContains(server.requests, "POST /api/activity/tasks/metadata/retry")
        }

    @Test
    fun aTaskShowsWhatItWorksOn(): TestResult {
        val item = ActivityItem("Northbound", "S1 · E2", "n.mkv", MediaKind.TV, "Anime", ActivityItemState.RUNNING)
        val items = listOf(
            item,
            item.copy(title = "Dredge", detail = null, state = ActivityItemState.FAILED, message = "Can't be read", finishedAt = now),
            item.copy(title = "Tide", state = ActivityItemState.DONE, finishedAt = now),
        )
        server.bodies["/api/activity/tasks/previews/items"] = json.encodeToString(ActivityItemsResponse(items))
        return check(ActivitySnapshot(1, listOf(previews))) {
            assertNotNull(button("Creating preview thumbnails")).click()
            waitUntil { "Northbound" in text() }
            assertEquals(listOf("Running", "Failed", "Finished"), root.all("h4").map { it.textContent })
            assertContains(text(), "Northbound · S1 · E2")
            assertContains(text(), "TV · Anime")
            assertContains(text(), "Can't be read")
        }
    }

    @Test
    fun finishedWorkShowsItsTitle(): TestResult {
        val item =
            ActivityItem("Dune", mediaKind = MediaKind.MOVIE, libraryName = "Movies", state = ActivityItemState.DONE, finishedAt = now)
        val refresh = entry(3).copy(kind = ActivityKind.METADATA, libraryName = null, added = 0, done = 1, itemCount = 1, item = item)
        server.bodies["$HISTORY/3/items"] = json.encodeToString(ActivityItemsResponse(listOf(item)))
        return check(entries = listOf(refresh, entry(2))) {
            waitUntil { "Refreshed metadata" in text() }
            assertContains(text(), "Dune · Movies")
            assertNull(button("Details: Scanned Library 2"))
            assertNotNull(button("Details: Refreshed metadata")).click()
            waitUntil { root.all("h4").isNotEmpty() }
            assertEquals(listOf("Finished"), root.all("h4").map { it.textContent })
        }
    }

    @Test
    fun problemsHaveOneAction(): TestResult {
        val show = ProblemGroupView(
            name = "Varnholm",
            libraryId = LibraryId("tv"),
            libraryName = "TV Shows",
            mediaKind = MediaKind.TV,
            files = 24,
            problems = mapOf(ProblemCode.NO_MATCH to 24),
            directoryId = DirectoryId("varnholm"),
        )
        val groups = listOf(
            show,
            show.copy(
                name = "Dredge.mkv",
                mediaKind = MediaKind.MOVIE,
                files = 1,
                problems = mapOf(ProblemCode.UNCERTAIN_MATCH to 1),
                directoryId = null,
                mediaLinkId = MediaLinkId("dredge"),
            ),
            show.copy(
                name = "tv2",
                files = 6,
                problems = mapOf(ProblemCode.PATH_UNAVAILABLE to 6),
                directoryId = DirectoryId("tv2"),
            ),
        )
        server.bodies[GROUPS] = json.encodeToString(ProblemGroupListView(groups, total = 3, files = 31))
        server.results["$GROUPS/tv2/retry"] = json.encodeToString(ProblemGroupResult(6))
        return check(ActivitySnapshot(1, attentionCount = 31, attentionAt = now), Permission.ManageCollection) {
            waitUntil { "Varnholm" in text() }
            assertEquals(listOf("Needs attention"), headings())
            val links = root.all("a").associate { it.textContent to it.getAttribute("href") }
            assertEquals("/settings/overview/files", links["Show all 31 files"])
            assertEquals("/settings/overview/files/problems/varnholm", links["Choose show"])
            assertEquals("/settings/overview/files/dredge", links["Review match"])

            assertNotNull(button("Try again: tv2")).click()
            waitUntil { "Processing 6 files again" in document.body!!.textContent.orEmpty() }
            assertContains(server.requests, "POST $GROUPS/tv2/retry")
        }
    }

    @Test
    fun whoManagesLibrariesDoesNotSeeTheServer() =
        check(ActivitySnapshot(1, listOf(previews)), Permission.ManageCollection, listOf(entry(1))) {
            assertContains(text(), "4 videos left")
            assertNull(button("Pause background work"))
            assertTrue(server.requests.none { HISTORY in it })
        }

    @Test
    fun onlyTheLatestWorkIsShownAtFirst() =
        check(entries = (9L downTo 1L).map { entry(it) }) {
            waitUntil { "Scanned Library 9" in text() }
            assertContains(text(), "12 added")
            assertContains(text(), "Scanned Library 5")
            assertFalse("Scanned Library 4" in text())
            assertNotNull(button("Show more")).click()
            waitUntil { "Scanned Library 1" in text() }
            assertContains(text(), "Scanned Library 1")
            assertNull(button("Show more"))
        }

    @Test
    fun finishedWorkIsLoadedWhenTheServerHasSavedIt() =
        runTest {
            var changedAt by mutableStateOf<Instant?>(null)
            server.bodies[HISTORY] = json.encodeToString(ActivityHistoryPage(listOf(entry(1))))
            composition = renderComposable(root) { FakeApp(server.client, router) { RecentActivity(changedAt) } }
            waitUntil { "Scanned Library 1" in text() }
            server.bodies[HISTORY] = json.encodeToString(ActivityHistoryPage(listOf(entry(2), entry(1))))
            changedAt = now
            waitUntil { "Scanned Library 2" in text() }
            assertContains(text(), "Scanned Library 2")
        }

    @Test
    fun filesThatFailedAreTriedAgain(): TestResult {
        server.bodies[FAILURES] = json.encodeToString(
            listOf(ActivityFailure(MediaLinkId("tide"), ActivityKind.PREVIEWS, "Inland Tide.mkv", "Movies", "Can't be read", now)),
        )
        return check(entries = listOf(entry(2, failed = 1), entry(1, failed = 4))) {
            val title = "Couldn't create thumbnails for 1 video"
            waitUntil { title in text() }
            assertEquals(1, root.all("button").count { it.textContent == "Show files" })
            assertNotNull(button("Show files: $title")).click()
            waitUntil { "Inland Tide.mkv" in text() }
            assertContains(text(), "Movies · Can't be read")
            assertNotNull(button("Try again")).click()
            waitUntil { "Inland Tide.mkv" !in text() }
            assertContains(server.requests, "POST $FAILURES/retry")
        }
    }

    @Test
    fun backgroundWorkIsPausedForAnHour() =
        check {
            assertNotNull(button("Pause background work")).click()
            waitUntil { button("For 1 hour") != null }
            assertNotNull(button("Until tomorrow"))
            assertNotNull(button("Until I resume it"))
            assertNotNull(button("For 1 hour")).click()
            waitUntil { server.changes.isNotEmpty() }
            assertContains(server.requests, "PUT /api/activity/pause")
            val request = json.decodeFromString<ActivityPauseRequest>(server.changes.single())
            assertTrue(request.isPaused)
            assertTrue(assertNotNull(request.until) - now in 59.minutes..61.minutes)
        }

    @Test
    fun pausedWorkIsResumed() =
        check(ActivitySnapshot(1, isPaused = true)) {
            assertContains(text(), "Background work is paused. Scans continue.")
            assertNotNull(button("Resume background work")).click()
            waitUntil { server.changes.isNotEmpty() }
            assertFalse(json.decodeFromString<ActivityPauseRequest>(server.changes.single()).isPaused)
        }

    @Test
    fun olderServersHaveToBeUpdated(): TestResult {
        server.unknown = setOf(NOW_PATH)
        return check(snapshot = null) {
            assertContains(text(), "Update the server")
            assertNull(button("Pause background work"))
            assertTrue(server.requests.none { HISTORY in it })
        }
    }

    @Test
    fun aFailedRequestCanBeRepeated() =
        check(snapshot = null) {
            assertContains(text(), "Couldn't load the activity.")
            server.bodies[NOW_PATH] = json.encodeToString(ActivitySnapshot(1))
            assertNotNull(button("Try again")).click()
            waitUntil { "Everything is up to date" in text() }
            assertContains(text(), "Everything is up to date")
        }
}
