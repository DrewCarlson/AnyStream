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
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.StorageDisk
import anystream.models.api.StorageFile
import anystream.models.api.StorageFiles
import anystream.models.api.StorageFilesResponse
import anystream.models.api.StorageFolder
import anystream.models.api.StorageLibrary
import anystream.models.api.StorageOverview
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import anystream.models.api.StorageTitle
import anystream.models.api.StorageTitles
import anystream.models.api.StorageVersion
import anystream.models.api.StorageVersions
import anystream.models.api.StorageVersionsResponse
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.screens.settings.library.StorageScreen
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

private const val PATH = "/api/storage"
private val EPISODES =
    listOf(StorageFile(MediaLinkId("e1"), "/tv/e1.mkv", 5, modifiedAt = 1), StorageFile(MediaLinkId("e2"), "/tv/e2.mkv", 6))

class StorageScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun version(
        id: String,
        sizeBytes: Long,
    ) = StorageVersion(
        MediaLink(
            id = MediaLinkId(id),
            metadataId = MetadataId("movie"),
            directoryId = DirectoryId("movies"),
            filePath = "/movies/$id.mkv",
            descriptor = Descriptor.VIDEO,
            mediaKind = MediaKind.MOVIE,
            type = MediaLinkType.LOCAL,
            createdAt = Instant.fromEpochSeconds(0),
            updatedAt = Instant.fromEpochSeconds(0),
            sizeBytes = sizeBytes,
        ),
        streams = emptyList(),
    )

    private fun check(block: suspend () -> Unit): TestResult =
        runTest {
            val movies = LibraryId("movies")
            server.bodies[PATH] = json.encodeToString(
                StorageOverview(
                    libraries = listOf(StorageLibrary(movies, "Movies", MediaKind.MOVIE, 3_000_000_000, 4)),
                    disks = listOf(
                        StorageDisk(listOf(StorageFolder(movies, "/movies", 3_000_000_000)), false, 4_000_000_000_000, 1_500_000_000_000),
                        StorageDisk(emptyList(), hasServerFiles = true),
                    ),
                    downloads = StorageFiles(5_000_000, 1),
                    preparedVersions = StorageFiles(0, 0),
                    previews = StorageFiles(7_000_000, 2),
                    arePreviewsEnabled = true,
                ),
            )
            server.bodies["$PATH/titles"] = json.encodeToString(
                StorageTitles(
                    listOf(
                        StorageTitle(MetadataId("show"), "Big show", 2_000_000_000, 3),
                        StorageTitle(MetadataId("movie"), "Small movie", 1_000_000_000, 1),
                    ),
                    total = 2,
                ),
            )
            server.results["$PATH/files"] = json.encodeToString(
                StorageFilesResponse(
                    EPISODES,
                ),
            )
            val files = listOf(version("a", 9), version("b", 9), version("c", 5))
            server.bodies["$PATH/versions"] = json.encodeToString(
                StorageVersionsResponse(listOf(StorageVersions(MetadataId("movie"), "Movie", files = files)), total = 1),
            )
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { StorageScreen() } }
            waitUntil { "Big show" in text() && "Disks" in text() }
            block()
        }

    private fun text() = root.textContent.orEmpty()

    private fun answerMonitored(vararg ids: String) {
        val version = WantedVersion(
            id = WantedVersionId("v"),
            libraryId = LibraryId("movies"),
            isMonitored = true,
            status = WantedStatus(WantedState.COMPLETE),
        )
        ids.forEach { id ->
            server.bodies["/api/wanted/$id"] = json.encodeToString(WantedTitleInfo(MetadataId(id), versions = listOf(version)))
        }
    }

    private fun click(label: String) =
        root.all("button, input[type=checkbox]").first { it.getAttribute("aria-label") == label || it.textContent == label }.click()

    @Test
    fun disksAndFilesAreShown() =
        check {
            assertContains(text(), "1.5 TB free of 4 TB")
            assertContains(text(), "Can't read this disk")
            assertContains(text(), "7 MB · 2 files")
            val deletions = root.all("button").mapNotNull { it.getAttribute("aria-label") }.filter { it.startsWith("Delete all") }
            assertEquals(listOf("Delete all: Transcoded files for devices"), deletions)
        }

    @Test
    fun selectedTitlesAreRemovedAfterAQuestion() =
        check {
            server.results["$PATH/remove"] = json.encodeToString(StorageRemovalResponse(3))
            click("Select Big show")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { "Remove 2 videos?" in text() }
            click("Cancel")
            assertFalse("POST $PATH/remove" in server.requests)

            click("Remove from library")
            waitUntil { "/tv/e2.mkv" in text() }
            assertFalse("delete the files" in text())
            click("Remove")
            waitUntil { "Removed 3 videos" in document.body!!.textContent.orEmpty() }
            val body = json.decodeFromString<StorageRemovalBody>(server.changes.last())
            assertEquals(StorageRemovalBody(EPISODES), body)
            waitUntil { "selected" !in text() }
            assertFalse("selected" in text())
            waitUntil { document.activeElement?.tagName == "UL" }
            assertEquals("UL", document.activeElement?.tagName)
        }

    @Test
    fun administratorsCanDeleteTheFiles() =
        check {
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            server.results["$PATH/remove"] = json.encodeToString(StorageRemovalResponse(3))
            click("Select Big show")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { "Also delete the files from disk" in text() }
            root.all("dialog input").single().click()
            waitUntil { "can't be undone" in text() }
            click("Delete files")
            waitUntil { "Deleted 3 videos" in document.body!!.textContent.orEmpty() }
            val body = json.decodeFromString<StorageRemovalBody>(server.changes.last())
            assertEquals(StorageRemovalBody(EPISODES, deleteFiles = true), body)
        }

    @Test
    fun deletedMoviesAreNoLongerMonitored() =
        check {
            server.session.writePermissions(setOf(Permission.ConfigureSystem, Permission.ManageTorrents))
            server.results["$PATH/remove"] = json.encodeToString(StorageRemovalResponse(1))
            answerMonitored("movie")
            click("Select Small movie")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { root.all("dialog input").isNotEmpty() }
            assertFalse("Stop monitoring" in text())
            root.all("dialog input").first().click()
            waitUntil { "Stop monitoring" in text() }
            click("Delete files")
            waitUntil { "POST $PATH/remove" in server.requests }
            val order = server.requests.filter { "/monitoring" in it || it == "POST $PATH/remove" }
            assertEquals(2, order.size, order.toString())
            assertContains(order.first(), "/api/wanted/monitoring")
        }

    @Test
    fun onlyTheTitlesOfTheQuestionAreNoLongerMonitored() =
        check {
            server.session.writePermissions(setOf(Permission.ConfigureSystem, Permission.ManageTorrents))
            server.results["$PATH/remove"] = json.encodeToString(StorageRemovalResponse(2))
            answerMonitored("show", "movie")
            val answer = CompletableDeferred<Unit>()
            server.beforeChange = { answer.await() }
            click("Select Big show")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { "POST $PATH/files" in server.requests }
            click("Select Small movie")
            waitUntil { "2 selected" in text() }
            click("Select Big show")
            waitUntil { "1 selected" in text() }
            answer.complete(Unit)
            waitUntil { root.all("dialog input").isNotEmpty() }
            root.all("dialog input").first().click()
            waitUntil { "Stop monitoring" in text() }
            click("Delete files")
            waitUntil { "POST $PATH/remove" in server.requests }
            val body = json.decodeFromString<UpdateMonitoringBody>(server.changes.single { "metadataIds" in it && "isMonitored" in it })
            assertEquals(listOf(MetadataId("show")), body.metadataIds)
        }

    @Test
    fun onlyTheLastQuestionIsAsked() =
        check {
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            val answer = CompletableDeferred<Unit>()
            server.beforeChange = { answer.await() }
            click("Select Big show")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { "POST $PATH/files" in server.requests }
            click("Select Small movie")
            waitUntil { "2 selected" in text() }
            click("Select Big show")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { server.requests.count { it == "POST $PATH/files" } == 2 }
            answer.complete(Unit)
            waitUntil { "GET /api/wanted/movie" in server.requests }
            settle()
            assertEquals(1, root.all("dialog").size)
            assertFalse("GET /api/wanted/show" in server.requests)
        }

    @Test
    fun filesAreOnlyDeletedOnceItIsKnownWhatIsMonitored() =
        check {
            server.session.writePermissions(setOf(Permission.ConfigureSystem, Permission.ManageTorrents))
            server.results["$PATH/remove"] = json.encodeToString(StorageRemovalResponse(1))
            server.results["/api/wanted/monitoring"] = ""
            val answer = CompletableDeferred<Unit>()
            server.beforeAnswer = { if (it == "/api/wanted/movie") answer.await() }
            click("Select Small movie")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { root.all("dialog input").isNotEmpty() }
            root.all("dialog input").first().click()
            waitUntil { "Checking what is monitored" in text() }
            val delete = root.all("dialog button").single { it.textContent == "Delete files" }.unsafeCast<HTMLButtonElement>()
            assertTrue(delete.disabled)
            // Nobody knows it then, so it can still be stopped.
            answer.complete(Unit)
            waitUntil { !delete.disabled }
            assertContains(text(), "Couldn't check")
            assertContains(text(), "Stop monitoring")
            delete.click()
            waitUntil { "POST $PATH/remove" in server.requests }
            assertTrue(server.requests.any { it.endsWith("/api/wanted/monitoring") })
        }

    @Test
    fun copiesAreMarkedAndFilesChosenOnTheirOwn() =
        check {
            click("Select Big show")
            click("Multiple versions")
            waitUntil { root.all(".as-list-tag").size == 2 }
            assertEquals(2, root.all(".as-list-tag").size)
            assertFalse("selected" in text())
            server.results["$PATH/remove"] = json.encodeToString(StorageRemovalResponse(1))
            click("Select /movies/b.mkv")
            waitUntil { "1 selected" in text() }
            click("Remove from library")
            waitUntil { "Remove 1 video?" in text() }
            click("Remove")
            waitUntil { server.changes.isNotEmpty() }
            val body = json.decodeFromString<StorageRemovalBody>(server.changes.last())
            assertEquals(StorageRemovalBody(listOf(StorageFile(MediaLinkId("b"), "/movies/b.mkv", 9))), body)
        }
}
