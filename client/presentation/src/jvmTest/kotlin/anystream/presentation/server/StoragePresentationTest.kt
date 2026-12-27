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
package anystream.presentation.server

import anystream.client.json
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.StorageDisk
import anystream.models.api.StorageFile
import anystream.models.api.StorageFiles
import anystream.models.api.StorageFilesBody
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
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.present
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val OVERVIEW = "/api/storage"
private const val TITLES = "/api/storage/titles"
private const val VERSIONS = "/api/storage/versions"
private const val FILES = "/api/storage/files"
private const val REMOVE = "/api/storage/remove"

class StoragePresentationTest :
    FunSpec({
        val movies = LibraryId("movies")

        fun overview(arePreviewsEnabled: Boolean = true) =
            StorageOverview(
                libraries = listOf(StorageLibrary(movies, "Movies", MediaKind.MOVIE, sizeBytes = 2_000_000_000_000, files = 1)),
                disks = listOf(
                    StorageDisk(
                        folders = listOf(StorageFolder(movies, "/movies", 2_000_000_000_000)),
                        hasServerFiles = true,
                        totalBytes = 4_000_000_000_000,
                        freeBytes = 1_000_000_000_000,
                    ),
                    StorageDisk(folders = listOf(StorageFolder(movies, "/gone", 0)), hasServerFiles = false),
                ),
                downloads = StorageFiles(5_000_000_000, 2),
                preparedVersions = StorageFiles(0, 0),
                previews = StorageFiles(3_000_000, 1),
                arePreviewsEnabled = arePreviewsEnabled,
            )

        fun title(id: String) = StorageTitle(MetadataId(id), "Title $id", 5_000_000_000, files = 2)

        fun server(titles: List<StorageTitle> = listOf(title("a"), title("b"))) =
            FakeServer().apply {
                bodies[OVERVIEW] = { json.encodeToString(overview()) }
                bodies[TITLES] = { json.encodeToString(StorageTitles(titles, titles.size)) }
            }

        fun FakeServer.presentStorage(
            vararg permissions: Permission,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = client()
            session.writePermissions(permissions.toSet())
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(OverviewPage.STORAGE)
            present({ presenter.model(props) }, block)
        }

        fun FakeServer.sent(path: String): List<String> =
            requests.filter { it.url.encodedPath == path && it.method == HttpMethod.Post }.map { (it.body as TextContent).text }

        test("sizes are readable from the smallest file to large disks") {
            listOf(0L, 5_000_000_000, 999_900_000_000, 999_999_999_999, 4_000_000_000_000).map(::formatStorage) shouldBe
                listOf("0 KB", "5.0 GB", "999.9 GB", "1.0 TB", "4.0 TB")
        }

        test("the summary shows the disks, the libraries and what the server made") {
            val summary = overview().toSummary()
            summary.disks shouldBe listOf(
                StorageDiskRow("Movies, Server files", listOf("1.0 TB free of 4.0 TB", "/movies · 2.0 TB"), usedShare = .75f),
                StorageDiskRow(
                    title = "Movies",
                    details = listOf("/gone · 0 KB"),
                    usedShare = null,
                    problem = "Can't read this disk. Check that it's connected.",
                ),
            )
            summary.libraries shouldBe listOf(StorageLibraryRow(movies, "Movies", "2.0 TB · 1 file", share = 1f))
            summary.serverFiles.map { it.details.first() to it.canDelete } shouldBe
                listOf("None" to false, "5.0 GB · 2 files" to true, "3 MB · 1 file" to false)
            summary.serverFiles.all { it.link == null } shouldBe true
            overview().freeLabel shouldBe "1 TB free"
            overview()
                .toSummary { SettingLink("Change setting", "storage", it.settingId) }
                .serverFiles
                .map { it.link?.id } shouldBe listOf("prepared.max_gb", "downloads.max_gb", "previews.enabled")
            overview(arePreviewsEnabled = false)
                .toSummary()
                .serverFiles
                .last()
                .canDelete shouldBe true
        }

        test("a failure is retried, and more titles are loaded") {
            val server = FakeServer()
            server.presentStorage(Permission.ManageCollection) { models ->
                val failed = models.awaitModel<StorageModel> { it.hasFailed && it.list.hasFailed && !it.list.isLoading }
                failed.summary.shouldBeNull()
                failed.list.items.shouldBeNull()
                server.bodies[OVERVIEW] = { json.encodeToString(overview()) }
                server.bodies[TITLES] = {
                    val offset = server.requests
                        .last { it.url.encodedPath == TITLES }
                        .url
                        .parameters["offset"]
                    val page = if (offset == "0") listOf(title("a"), title("b")) else listOf(title("b"), title("c"))
                    json.encodeToString(StorageTitles(page, total = 4))
                }
                failed.list.onRetry()
                val loaded = models.awaitModel<StorageModel> {
                    it.summary != null && it.list.items != null && !it.list.isLoading
                }
                loaded.list.hasMore shouldBe true
                loaded.list.items
                    .shouldNotBeNull()
                    .first() shouldBe StorageItem.Title(MetadataId("a"), "Title a", "2 videos", "5.0 GB")
                loaded.list.onLoadMore()
                // The one that moved to the next page is only there once.
                val all = models.awaitModel<StorageModel> { !it.list.hasMore && !it.list.isLoading }
                all.list.items
                    .shouldNotBeNull()
                    .map { it.id.value } shouldBe listOf("a", "b", "c")
            }
        }

        test("the exact files of the selected titles are shown before they are removed") {
            val files = listOf(
                StorageFile(MediaLinkId("1"), "/movies/a.mkv", 3_000_000_000, modifiedAt = 5),
                StorageFile(MediaLinkId("2"), "/movies/b.mkv", 2_000_000_000),
            )
            val server = server()
            server.bodies[FILES] = { json.encodeToString(StorageFilesResponse(files)) }
            server.presentStorage(Permission.Global) { models ->
                val loaded = models.awaitModel<StorageModel> { it.list.items != null && !it.list.isLoading }
                loaded.list.onSelectAll()
                val selected = models.awaitModel<StorageModel> { it.list.selectedCount == 2 }
                selected.list.onRemoveSelected()
                val asked = models.awaitModel<StorageModel> { it.removal != null && !it.isBusy }
                val removal = asked.removal.shouldNotBeNull()
                removal.files shouldBe files
                removal.size shouldBe "5.0 GB"
                removal.canDeleteFiles shouldBe true

                removal.onRemove(true)
                val failed = models.awaitModel<StorageModel> { it.feedback.message != null && !it.isBusy }
                failed.feedback.message shouldBe "Couldn't delete 2 videos"
                failed.removal.shouldBeNull()
                failed.feedback.onShown()

                server.bodies[REMOVE] = { json.encodeToString(StorageRemovalResponse(removedFiles = 1, failedFiles = 1)) }
                server.bodies[TITLES] = { json.encodeToString(StorageTitles(listOf(title("b")), 1)) }
                removal.onRemove(true)
                val message = models
                    .awaitModel<StorageModel> {
                        it.feedback.message
                            .orEmpty()
                            .startsWith("Deleted")
                    }.feedback.message
                    .shouldNotBeNull()
                message shouldStartWith "Deleted 1 video. Couldn't delete 1 video. The disk"
                // What is still there stays selected.
                models.awaitModel<StorageModel> { it.list.selectedTitles == setOf(MetadataId("b")) }
            }
            json.decodeFromString<StorageFilesBody>(server.sent(FILES).single()) shouldBe
                StorageFilesBody(listOf(MetadataId("a"), MetadataId("b")))
            json.decodeFromString<StorageRemovalBody>(server.sent(REMOVE).last()) shouldBe StorageRemovalBody(files, deleteFiles = true)
        }

        test("a title that isn't selected is removed alone, and only administrators delete files") {
            val server = server()
            server.bodies[FILES] = { json.encodeToString(StorageFilesResponse(emptyList())) }
            server.presentStorage(Permission.ManageCollection) { models ->
                val loaded = models.awaitModel<StorageModel> { it.list.items != null && !it.list.isLoading }
                loaded.list.onToggleTitle(MetadataId("a"))
                loaded.list.onRemoveTitle(MetadataId("b"))
                val gone = models.awaitModel<StorageModel> { it.feedback.message != null && !it.isBusy }
                gone.feedback.message shouldBe "These files are already gone"
                gone.removal.shouldBeNull()
                gone.feedback.onShown()
                server.bodies[FILES] = { json.encodeToString(StorageFilesResponse(listOf(StorageFile(MediaLinkId("1"), "/b.mkv", 1)))) }
                gone.list.onRemoveTitle(MetadataId("b"))
                val asked = models.awaitModel<StorageModel> { it.removal != null }
                asked.removal.shouldNotBeNull().canDeleteFiles shouldBe false
            }
            json.decodeFromString<StorageFilesBody>(server.sent(FILES).last()).titleIds shouldBe listOf(MetadataId("b"))
        }

        test("many files are removed in parts, and what is left after a failure is told") {
            val files = List(60) { StorageFile(MediaLinkId("$it"), "/movies/$it.mkv", 1_000_000) }
            val server = server()
            server.bodies[FILES] = { json.encodeToString(StorageFilesResponse(files)) }
            server.bodies[REMOVE] = {
                check(server.sent(REMOVE).size < 3) { "The connection was lost" }
                json.encodeToString(StorageRemovalResponse(25))
            }
            server.presentStorage(Permission.ManageCollection) { models ->
                val loaded = models.awaitModel<StorageModel> { it.list.items != null && !it.list.isLoading }
                loaded.list.onRemoveTitle(MetadataId("a"))
                val asked = models.awaitModel<StorageModel> { it.removal != null && !it.isBusy }
                asked.removal.shouldNotBeNull().onRemove(false)
                val left = models.awaitModel<StorageModel> { it.feedback.message != null }
                left.feedback.message shouldBe "Removed 50 videos. Couldn't remove 10 videos"
            }
            server.sent(REMOVE).flatMap { json.decodeFromString<StorageRemovalBody>(it).files } shouldBe files
        }

        test("single versions are removed as they were shown, without asking the server again") {
            val pilot = episode(1, 2)
            val links = listOf("x", "y").map { link(pilot, it).copy(filePath = "/tv/$it.mkv", sizeBytes = 7_000_000, modifiedAt = 9) }
            val versions = StorageVersions(
                id = pilot.id,
                title = "Pilot",
                showTitle = "Show",
                season = 1,
                episode = 2,
                files = links.map { StorageVersion(it, emptyList()) },
            )
            val server = server()
            server.bodies[VERSIONS] = { json.encodeToString(StorageVersionsResponse(listOf(versions), 1)) }
            server.bodies[REMOVE] = { json.encodeToString(StorageRemovalResponse(1)) }
            server.presentStorage(Permission.ManageCollection) { models ->
                val loaded = models.awaitModel<StorageModel> { it.list.items != null }
                loaded.list.onToggleTitle(MetadataId("a"))
                loaded.list.onFilterChanged(StorageFilter(StorageView.VERSIONS, movies))
                val shown = models.awaitModel<StorageModel> {
                    it.list.filter.view == StorageView.VERSIONS && it.list.items != null
                }
                shown.list.selectedCount shouldBe 0
                val item = shown.list.items
                    .shouldNotBeNull()
                    .single() as StorageItem.Versions
                item.title shouldBe "Show · S1 E2 · Pilot"
                item.files shouldBe links.map { StorageVersionRow(StorageFile(it), "7 MB", isDuplicate = true) }

                shown.list.onRemoveFile(MediaLinkId("y"))
                val removal = models.awaitModel<StorageModel> { it.removal != null }.removal.shouldNotBeNull()
                removal.files shouldBe listOf(StorageFile(links[1]))
                removal.onRemove(false)
                models.awaitModel<StorageModel> { it.feedback.message == "Removed 1 video" }
            }
            server.sent(FILES).size shouldBe 0
            json.decodeFromString<StorageRemovalBody>(server.sent(REMOVE).single()) shouldBe
                StorageRemovalBody(listOf(StorageFile(links[1])))
            server.requests
                .first { it.url.encodedPath == VERSIONS }
                .url.parameters["libraryId"] shouldBe "movies"
        }

        test("titles that weren't watched lately tell when they were") {
            val now = Clock.System.now()
            val old = StorageTitle(MetadataId("old"), "Old", 1_000_000_000, files = 1, lastWatchedAt = now - 800.days)
            val server = server(listOf(old, title("never")))
            server.presentStorage(Permission.ManageCollection) { models ->
                val loaded = models.awaitModel<StorageModel> { it.list.items != null }
                loaded.list.onFilterChanged(StorageFilter(StorageView.UNWATCHED, unwatchedDays = 90))
                val shown = models.awaitModel<StorageModel> {
                    it.list.filter.view == StorageView.UNWATCHED && it.list.items != null
                }
                val details = shown.list.items
                    .shouldNotBeNull()
                    .map { (it as StorageItem.Title).details }
                details shouldBe listOf("1 video · Watched 2 years ago", "2 videos · Never watched")
            }
            val asked = server.requests.filter { it.url.encodedPath == TITLES }.map { it.url.parameters["unwatchedDays"] }
            (asked.first() to asked.last()) shouldBe (null to "90")
        }

        test("what the server made is deleted, and the sizes are loaded again") {
            val server = server()
            server.presentStorage(Permission.ManageCollection) { models ->
                val loaded = models.awaitModel<StorageModel> { it.summary != null }
                loaded.onDeleteServerFiles(ServerFilesKind.PREPARED_VERSIONS)
                val failed = models.awaitModel<StorageModel> { it.feedback.message != null && !it.isBusy }
                failed.feedback.message shouldBe "Couldn't delete the files. Try again."
                failed.feedback.onShown()
                server.bodies["/api/storage/downloads"] = { "" }
                failed.onDeleteServerFiles(ServerFilesKind.DOWNLOADS)
                models.awaitModel<StorageModel> { it.feedback.message == "Deleting files" }
            }
            val deletions = server.requests.filter { it.method == HttpMethod.Delete }
            deletions.map { it.url.encodedPath } shouldBe listOf("/api/prepared-versions", "/api/storage/downloads")
            deletions.first().url.parameters["state"] shouldBe "READY"
            (server.requests.count { it.url.encodedPath == OVERVIEW } > 1) shouldBe true
        }
    })
