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
package anystream.screens.settings.library

import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.activity.FolderCard
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.LibraryFoldersView
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.models.api.OperationKindView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupView
import anystream.models.api.TriggerView
import anystream.settle
import anystream.waitUntil
import io.ktor.websocket.Frame
import kotlinx.browser.document
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class LibraryStatusTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null

    private val library = Library(LibraryId("docs"), MediaKind.MOVIE, "Documentaries")
    private val newFolder = FolderView(DirectoryId("folder"), library.id, "/media/documentaries", 0, 0, 0, null)
    private val folder = newFolder.copy(itemsCount = 2_406, unmatchedCount = 8, readyCount = 2_398, lastScanCompletedAt = 1)
    private val scan = ActivityTask(
        id = "scan:docs",
        kind = ActivityKind.SCAN,
        state = ActivityState.RUNNING,
        libraryId = library.id,
        libraryName = library.name,
        canCancel = true,
        startedAt = Instant.fromEpochMilliseconds(0),
    )

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        server.client.notifications.close()
        root.remove()
    }

    private fun snapshot(vararg tasks: ActivityTask) = ActivitySnapshot(revision = 1, tasks = tasks.toList())

    private fun run(kind: OperationKindView) =
        OperationSummaryView(
            rootJobId = 1,
            kind = kind,
            trigger = TriggerView.MANUAL,
            libraryId = library.id,
            libraryName = library.name,
            directoryId = folder.directoryId,
            targetPath = folder.path,
            state = OperationStateView.Running,
            startedAt = 1,
            completedAt = null,
            totalDescendants = 1,
            pendingCount = 0,
            runningCount = 1,
            doneCount = 0,
            failedCount = 0,
            cancelledCount = 0,
            perStageProgress = emptyMap(),
            dominantStage = null,
            itemsAdded = 0,
            itemsFailed = 0,
            itemsSkipped = 0,
            lastError = null,
            filesTotal = 10,
            filesProcessed = 4,
            discoveryComplete = true,
        )

    private fun text() = root.textContent.orEmpty()

    private fun buttons() = root.all("button").map { it.textContent.orEmpty() }

    private fun click(label: String) = root.all("button").first { it.textContent == label }.click()

    @Test
    fun aScanIsShownWithWhatIsKnown() {
        val finding = assertNotNull(libraryScan(library.id, listOf(newFolder), snapshot(scan.copy(done = 2_140))))
        assertEquals("Finding files", finding.title)
        assertEquals("2,140 so far", finding.details)
        assertNull(finding.progress)
        assertFalse(finding.hasTitles)

        val adding = assertNotNull(libraryScan(library.id, listOf(newFolder), snapshot(scan.copy(done = 861, total = 2_406))))
        assertEquals("Adding files", adding.title)
        assertEquals("861 of 2,406 files", adding.details)
        assertEquals("Checking files", libraryScan(library.id, listOf(folder), snapshot(scan.copy(total = 5)))?.title)

        val waiting = scan.copy(state = ActivityState.WAITING, waiting = ActivityWaitingReason.PROVIDER)
        assertEquals("The metadata provider isn't responding", libraryScan(library.id, listOf(folder), snapshot(waiting))?.details)
    }

    @Test
    fun onlyScansOfTheLibraryCount() {
        val refreshed = folder.copy(activeOperation = run(OperationKindView.REFRESH_METADATA))
        val other = scan.copy(id = "scan:other", libraryId = LibraryId("other"))
        assertNull(libraryScan(library.id, listOf(refreshed), snapshot(other, scan.copy(id = "metadata", kind = ActivityKind.METADATA))))
        assertNull(libraryScan(library.id, listOf(refreshed), null))
        assertNull(libraryScan(library.id, listOf(folder), snapshot(scan.copy(state = ActivityState.DONE))))
    }

    @Test
    fun olderServersTellTheProgressOfEachFolder() {
        val folders = List(2) { folder.copy(activeOperation = run(OperationKindView.SCAN)) }
        assertEquals("8 of 20 files", libraryScan(library.id, folders, null)?.details)
    }

    @Test
    fun aNewLibraryShowsItsProgressUntilItsFilesAreAdded() =
        runTest {
            var folders by mutableStateOf(emptyList<FolderView>())
            var activity by mutableStateOf(snapshot())
            composition = renderComposable(root) {
                FakeApp(server.client, router) { LibraryStatus(library, folders, activity) }
            }
            settle()
            activity = snapshot(scan.copy(done = 2_140))
            folders = listOf(newFolder)
            waitUntil { "2,140 so far" in text() }
            assertEquals(listOf("Cancel"), buttons())

            activity = snapshot(scan.copy(done = 861, total = 2_406))
            waitUntil { "861 of 2,406 files" in text() }
            assertEquals(listOf("Open library", "Cancel"), buttons())
            click("Cancel")
            waitUntil { server.requests.any { it.startsWith("POST /api/activity/tasks/scan") } }
            assertEquals(1, server.requests.count { it.startsWith("POST /api/activity/tasks/scan") })

            activity = snapshot(scan.copy(id = "previews", kind = ActivityKind.PREVIEWS, libraryId = null))
            folders = listOf(folder)
            waitUntil { "2,398 files added" in text() }
            assertContains(text(), "8 files need attention. Thumbnails follow in the background.")
            click("Open library")
            click("Review 8 files")
            assertEquals(listOf("/library/docs", "/settings/library/items?libraryId=docs"), router.opened.toList())
        }

    @Test
    fun problemsAreListedWithTheirFolders() =
        runTest {
            val group = ProblemGroupView("Varnholm", library.id, library.name, MediaKind.MOVIE, 5, emptyMap(), DirectoryId("varnholm"))
            server.bodies["/api/activity/problems/groups"] = json.encodeToString(
                ProblemGroupListView(listOf(group, group.copy(name = "Tidewrack", files = 2)), total = 3, files = 8),
            )
            composition = renderComposable(root) {
                FakeApp(server.client, router) { LibraryStatus(library, listOf(folder), snapshot()) }
            }
            waitUntil { "Varnholm" in text() }
            assertContains(text(), "8 files need attention")
            assertContains(text(), "5 in Varnholm, 2 in Tidewrack, and 1 more")
            assertFalse("files added" in text())
        }

    /** Shows the page with [library] and its only folder. What is sent to the returned flow reaches the page. */
    private suspend fun showLibrary(folder: FolderView): MutableStateFlow<ActivitySnapshot> {
        val folders = LibraryFoldersView(library.id, library.name, library.mediaKind, listOf(folder))
        server.bodies["/api/library"] = json.encodeToString(listOf(library))
        server.bodies["/api/activity/folders"] = json.encodeToString(FolderListView(listOf(folders)))
        val sent = MutableStateFlow(snapshot())
        server.onNotifications = {
            sent.collect { incoming.send(Frame.Text(json.encodeToString(NotificationBatch(listOf(Notification.ActivityChanged(it)))))) }
        }
        server.client.library.getLibraries()
        server.client.notifications.start()
        val shown = server.client.activityStatus.snapshot
        waitUntil { shown.value != null }
        assertNotNull(shown.value)

        composition = renderComposable(root) { FakeApp(server.client, router) { LibrariesScreen(onOpenTasks = {}) } }
        return sent
    }

    @Test
    fun theOnlyFolderCanBeCanceledWhileItsFirstScanWaitsForMetadata() =
        runTest {
            showLibrary(newFolder.copy(activeOperation = run(OperationKindView.SCAN)))
            waitUntil { "Scanning" in text() }
            assertEquals(1, buttons().count { it == "Cancel" })
        }

    @Test
    fun theOnlyFolderShowsWhatTheLibraryDoesNot() =
        runTest {
            val artwork = run(OperationKindView.SCAN)
                .copy(state = OperationStateView.Completed, completedAt = 2, filesProcessed = 10, backgroundTasks = 3)
            val sent = showLibrary(folder.copy(activeOperation = artwork))
            waitUntil { "Updating artwork" in text() }
            assertContains(text(), "Updating artwork")
            assertContains(text(), "Files processed")
            assertFalse("Scanning" in text())
            assertContains(buttons(), "Cancel")

            // The library shows it now.
            sent.value = snapshot(scan.copy(done = 4, total = 10))
            waitUntil { "4 of 10 files" in text() }
            assertContains(text(), "4 of 10 files")
            assertFalse("Files processed" in text())
            assertEquals(1, buttons().count { it == "Cancel" })
        }

    @Test
    fun refreshingOneTitleKeepsTheStatusOfItsFolder() =
        runTest {
            composition = renderComposable(root) {
                FolderCard(folder.copy(activeOperation = run(OperationKindView.REFRESH_METADATA)), onRescan = {}, onCancel = {})
            }
            assertContains(text(), "Needs attention")
            assertEquals(listOf("Scan folder"), buttons())
        }

    @Test
    fun runDetailsAreOnlyForThoseWhoCanSeeThem() =
        runTest {
            composition = renderComposable(root) {
                val scanned = folder.copy(activeOperation = run(OperationKindView.SCAN))
                FolderCard(scanned, onRescan = {}, onCancel = null, showsProgress = false)
            }
            assertContains(text(), "Scanning")
            assertEquals(emptyList(), buttons())
        }
}
