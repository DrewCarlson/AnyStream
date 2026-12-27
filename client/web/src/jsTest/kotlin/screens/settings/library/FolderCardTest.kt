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
import androidx.compose.runtime.setValue
import anystream.all
import anystream.components.activity.FolderCard
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.FolderView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.TriggerView
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class FolderCardTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var composition: Composition? = null

    private val library = Library(LibraryId("docs"), MediaKind.MOVIE, "Documentaries")
    private val newFolder = FolderView(DirectoryId("folder"), library.id, "/media/documentaries", 0, 0, 0, null)
    private val folder = newFolder.copy(itemsCount = 2_406, unmatchedCount = 8, readyCount = 2_398, lastScanCompletedAt = 1)

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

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
