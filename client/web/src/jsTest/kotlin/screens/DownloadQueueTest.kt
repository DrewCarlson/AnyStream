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
package anystream.screens

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.OtherReleaseState
import anystream.models.Permission
import anystream.models.RecycledFileId
import anystream.models.ReleaseProviderId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionEvent
import anystream.models.api.AcquisitionFile
import anystream.models.api.AcquisitionFilesResponse
import anystream.models.api.AcquisitionHistoryResponse
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AddAcquisitionBody
import anystream.models.api.AddWantedBody
import anystream.models.api.AssignFilesBody
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.ClientStatus
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.FileInTheWay
import anystream.models.api.FilesInTheWay
import anystream.models.api.ImportDownloadBody
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.RecycledFilesResponse
import anystream.models.api.SearchResponse
import anystream.models.api.SearchableProvider
import anystream.models.api.SearchableProvidersResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedLookupResponse
import anystream.models.api.WantedLookupResult
import anystream.models.api.WantedTitleInfo
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val QUEUE = "/api/acquisitions"

class DownloadQueueTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val movies = library("movies", MediaKind.MOVIE)
    private val moreMovies = library("more-movies", MediaKind.MOVIE)
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun library(
        name: String,
        kind: MediaKind,
        isSetUp: Boolean = true,
    ) = DownloadLibrary(LibraryId(name), name, kind, isSetUp)

    private fun acquisition(
        id: String,
        state: AcquisitionState,
        title: String? = "Title $id",
        episodes: List<AcquisitionEpisode> = emptyList(),
        reason: AcquisitionReason? = null,
        action: AcquisitionAction? = null,
        blockedReason: AcquisitionReason? = null,
        otherRelease: OtherReleaseState? = null,
        keptReason: AcquisitionKeptReason? = null,
        isSuperseded: Boolean = false,
        previousId: AcquisitionId? = null,
        sizeBytes: Long = 100,
        chosenBy: ChosenBy? = null,
    ) = AcquisitionInfo(
        id = AcquisitionId(id),
        protocol = null,
        metadataId = title?.let { MetadataId("title-$id") },
        title = title,
        episodes = episodes,
        libraryName = "Movies",
        state = state,
        clientState = ClientDownloadState.DOWNLOADING,
        reason = reason,
        action = action,
        blockedReason = blockedReason,
        otherRelease = otherRelease,
        keptReason = keptReason,
        isSuperseded = isSuperseded,
        previousId = previousId,
        chosenBy = chosenBy,
        isPrivate = true.takeIf { keptReason == AcquisitionKeptReason.PRIVATE_TRACKER },
        releaseTitle = "Release.$id.1080p-GRP",
        clientName = "Home",
        sizeBytes = sizeBytes,
        leftBytes = sizeBytes / 2,
        canPause = true,
        createdAt = Instant.fromEpochSeconds(0),
    )

    private fun problem(
        id: String,
        reason: AcquisitionReason,
        action: AcquisitionAction,
        episodes: List<AcquisitionEpisode> = emptyList(),
    ) = acquisition(id, AcquisitionState.NEEDS_ATTENTION, episodes = episodes, reason = reason, action = action)

    private fun open(
        vararg acquisitions: AcquisitionInfo,
        tab: DownloadsTab = DownloadsTab.QUEUE,
        libraries: List<DownloadLibrary> = listOf(movies),
        events: List<AcquisitionEvent> = emptyList(),
        permissions: Set<Permission> = setOf(Permission.ManageTorrents),
        ownId: AcquisitionId? = null,
    ) {
        val client = ClientStatus(DownloadClientId("home"), "Home", DownloadClientType.QBITTORRENT, isWorking = true, protocol = null)
        server.bodies[QUEUE] = json.encodeToString(AcquisitionsResponse(acquisitions.toList(), listOf(client)))
        server.bodies["$QUEUE/libraries"] = json.encodeToString(DownloadLibrariesResponse(libraries))
        server.bodies["$QUEUE/history"] = json.encodeToString(AcquisitionHistoryResponse(events))
        server.bodies["$QUEUE/recycled"] = json.encodeToString(RecycledFilesResponse())
        server.bodies["$QUEUE/recycled/old/files-in-the-way"] = json.encodeToString(FilesInTheWay())
        val download = ClientDownloadInfo(
            clientId = DownloadClientId("home"),
            id = "by-hand",
            name = "By hand",
            protocol = null,
            state = ClientDownloadState.FINISHED,
            sizeBytes = 1,
            leftBytes = 0,
            acquisitionId = ownId,
            isOwn = ownId != null,
        )
        server.bodies["/api/client-downloads"] = json.encodeToString(ClientDownloadsResponse(listOf(client), listOf(download)))
        server.session.writePermissions(permissions)
        composition = renderComposable(root) { FakeApp(server.client, router) { DownloadsScreen(tab) } }
    }

    private fun text() = root.textContent.orEmpty()

    private fun buttons(name: String) =
        root.all("button").filter { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private fun button(name: String) = buttons(name).single()

    private fun tabs() = root.all(".as-activity-tab").map { it.firstChild?.textContent }

    private suspend fun choose(
        name: String,
        entry: String,
    ) {
        button("More options for $name").click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent?.trim() == entry }.click()
        waitUntil { root.all("dialog").isNotEmpty() }
    }

    private suspend fun enter(
        field: HTMLElement,
        value: String,
    ) {
        field.asDynamic().value = value
        field.dispatchEvent(Event("input", EventInit(bubbles = true)))
        settle(50)
    }

    private suspend fun select(
        label: String,
        index: Int,
    ) {
        val select = root.all("dialog select").single { it.getAttribute("aria-label") == label } as HTMLSelectElement
        select.selectedIndex = index
        select.dispatchEvent(Event("change", EventInit(bubbles = true)))
        settle(50)
    }

    /** Searches a title in the dialog and takes the first result. */
    private suspend fun chooseTitle(result: WantedLookupResult) {
        server.bodies["/api/wanted/lookup"] = json.encodeToString(WantedLookupResponse(listOf(result)))
        waitUntil { root.all("dialog input[placeholder=Search]").isNotEmpty() }
        enter(root.all("dialog input[placeholder=Search]").single(), "Varn")
        waitUntil { root.all(".as-title-result").isNotEmpty() }
        root.all(".as-title-result").first().click()
        waitUntil { root.all(".as-title-result").isEmpty() }
    }

    @Test
    fun problemsComeFirstAndTitlesLeadToTheirPage() =
        runTest {
            val episodes = (1..8).map { AcquisitionEpisode(MetadataId("e$it"), 1, it) }
            open(
                acquisition("a", AcquisitionState.DOWNLOADING, episodes = episodes),
                problem("b", AcquisitionReason.NOT_WRITABLE, AcquisitionAction.TRY_AGAIN),
            )
            waitUntil { root.all(".as-download").size == 2 }
            assertEquals(listOf("Needs attention", "Downloading"), root.all("h3").map { it.textContent })
            val rows = root.all(".as-download").map { it.textContent.orEmpty() }
            assertContains(rows[0], "This server isn't allowed to write to the library folder")
            assertContains(rows[1], "Season 1 · Episodes 1–8")
            assertContains(rows[1], "Downloading · 50%")
            assertContains(rows[1], "Release.a.1080p-GRP")
            root.all(".as-download a").first().click()
            assertEquals(listOf("/media/title-b"), router.opened)
        }

    @Test
    fun aProblemIsSolvedByItsButton() =
        runTest {
            open(
                problem("a", AcquisitionReason.CLIENT_ERROR, AcquisitionAction.TRY_AGAIN),
                problem("b", AcquisitionReason.FILE_EXISTS, AcquisitionAction.REPLACE_FILE),
                problem("c", AcquisitionReason.WRONG_QUALITY, AcquisitionAction.TRY_AGAIN),
            )
            waitUntil { root.all(".as-download").size == 3 }
            assertEquals(1, buttons("Import anyway: Title c").size)
            button("Try again: Title a").click()
            waitUntil { "POST $QUEUE/a/retry" in server.requests }
            assertContains(server.requests, "POST $QUEUE/a/retry")
        }

    @Test
    fun theFilesInTheWayAreNamedBeforeTheyAreReplaced() =
        runTest {
            val lost = AcquisitionEpisode(MetadataId("e2"), 1, 2)
            val files = listOf(
                FileInTheWay(0, "my recording.mkv", sizeBytes = 5, modifiedAt = 7, lostEpisodes = listOf(lost)),
                FileInTheWay(1, "other.mkv", sizeBytes = 6, modifiedAt = 8, otherVersion = "1080p"),
            )
            server.bodies["$QUEUE/b/files-in-the-way"] = json.encodeToString(FilesInTheWay(files))
            open(problem("b", AcquisitionReason.FILE_EXISTS, AcquisitionAction.REPLACE_FILE))
            waitUntil { root.all(".as-download").isNotEmpty() }
            button("Replace file: Title b").click()
            waitUntil { "other.mkv" in text() }
            assertContains(text(), "my recording.mkv")
            assertContains(text(), "The download doesn't have S1 E2")
            assertContains(text(), "It belongs to your 1080p version")
            assertTrue(server.requests.none { it.startsWith("POST $QUEUE/b") })
            server.failures["POST $QUEUE/b/replace"] = json.encodeToString(AcquisitionError(AcquisitionProblem.FILES_CHANGED))
            button("Replace").click()
            waitUntil { "have changed" in text() }
            server.failures -= "POST $QUEUE/b/replace"
            button("Replace").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals(FilesInTheWay(files), json.decodeFromString<FilesInTheWay>(server.changes.last()))
        }

    @Test
    fun onlyAdministratorsAreSentToTheFileNames() =
        runTest {
            val waiting = problem("a", AcquisitionReason.IMPORT_NOT_SET_UP, AcquisitionAction.SET_UP_IMPORT)
            open(waiting)
            waitUntil { "aren't set up" in text() }
            assertContains(text(), "Ask a server administrator to set them up.")
            assertTrue(root.all(".as-download-action").isEmpty())

            composition?.dispose()
            open(waiting, permissions = setOf(Permission.ManageTorrents, Permission.ConfigureSystem))
            waitUntil { root.all(".as-download-action a").isNotEmpty() }
            root.all(".as-download-action a").single().click()
            assertEquals(listOf("/settings/downloads#downloads.names"), router.opened)
        }

    @Test
    fun missingFileNamesAreToldBeforeTheFirstDownload() =
        runTest {
            open(libraries = listOf(library("movies", MediaKind.MOVIE, isSetUp = false)))
            waitUntil { "File names aren't set up yet" in text() }
            assertContains(text(), "File names aren't set up yet")
            assertContains(text(), "Nothing is downloading")
        }

    @Test
    fun aTabWithoutContentIsNotShown() =
        runTest {
            open()
            waitUntil { tabs().size == 2 }
            assertEquals(listOf<String?>("Queue", "All downloads"), tabs())
        }

    @Test
    fun usersWithLimitsOnlySeeTheQueue() =
        runTest {
            server.forbidden = setOf("/api/client-downloads")
            open(acquisition("a", AcquisitionState.DOWNLOADING))
            waitUntil { "GET /api/client-downloads" in server.requests }
            settle()
            assertTrue(tabs().isEmpty())
            // They couldn't see a download without a title anymore.
            button("Add download").click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            enter(root.all("dialog input[type=text]").first(), "magnet:?xt=urn:btih:abc")
            assertContains(text(), "Choose what the download is for.")
            assertTrue(button("Add").hasAttribute("disabled"))
        }

    @Test
    fun aRecentFailureIsNotLost() =
        runTest {
            val failure = AcquisitionEvent(
                id = 1,
                happenedAt = Clock.System.now(),
                kind = AcquisitionEventKind.FAILED,
                metadataId = MetadataId("gone"),
                title = "Varnholm",
                reason = AcquisitionReason.INCOMPLETE,
            )
            open(events = listOf(failure))
            waitUntil { "Varnholm" in text() }
            assertEquals(listOf<String?>("Failed"), root.all("h3").map { it.textContent })
            assertContains(text(), "Download failed · Parts of the download are missing")

            val movie = Movie(
                id = MetadataId("gone"),
                title = "Varnholm",
                overview = "",
                tmdbId = 1,
                imdbId = null,
                runtime = 100.minutes,
                releaseDate = null,
                createdAt = Instant.fromEpochSeconds(0),
                contentRating = null,
            )
            server.bodies["/api/media/gone"] = json.encodeToString<MediaLookupResponse>(MovieResponse(movie))
            button("Add download for Varnholm").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(
                root
                    .all("dialog")
                    .single()
                    .textContent
                    .orEmpty(),
                "Add download for Varnholm",
            )
        }

    private fun failed(
        id: String,
        otherRelease: OtherReleaseState? = null,
        keptReason: AcquisitionKeptReason? = null,
    ) = acquisition(
        id = id,
        state = AcquisitionState.FAILED,
        reason = AcquisitionReason.SAMPLE,
        otherRelease = otherRelease,
        keptReason = keptReason,
        sizeBytes = 4_000_000_000,
    )

    private fun hasSites() {
        val site = SearchableProvider(ReleaseProviderId("site"), "Site", protocol = null)
        server.bodies["/api/releases/providers"] = json.encodeToString(SearchableProvidersResponse(listOf(site)))
    }

    @Test
    fun failedDownloadsSayWhatComesNext() =
        runTest {
            hasSites()
            val event = AcquisitionEvent(
                id = 1,
                happenedAt = Clock.System.now(),
                kind = AcquisitionEventKind.FAILED,
                acquisitionId = AcquisitionId("a"),
                title = "Title a",
            )
            open(
                failed("a", OtherReleaseState.SEARCHING),
                failed("b", OtherReleaseState.NOT_FOUND),
                failed("c", keptReason = AcquisitionKeptReason.PRIVATE_TRACKER),
                acquisition("d", AcquisitionState.DOWNLOADING, isSuperseded = true, otherRelease = OtherReleaseState.SEARCHING),
                events = listOf(event),
            )
            waitUntil { buttons("Show releases for Title b").isNotEmpty() }
            assertEquals(listOf<String?>("Failed"), root.all("h3").map { it.textContent })
            val rows = root.all(".as-download").map { it.textContent.orEmpty() }
            assertEquals(4, rows.size)
            assertContains(rows[0], "Looking for another release")
            assertContains(rows[0], "The video is only a sample")
            assertContains(rows[1], "No other release found")
            assertContains(rows[2], "Its files (2.0 GB) stay in Home because it's from a private tracker")
            assertContains(rows[3], "Looking for another release")
            assertContains(rows[3], "No sources were found")
            assertTrue(root.all(".as-download-progress").isEmpty())
            assertTrue(buttons("Pause Title d").isEmpty())
            // Only those that a person has to do something about have a button.
            assertEquals(
                listOf<String?>("Show releases for Title b", "Remove Title c"),
                root.all(".as-download-action button").map { it.getAttribute("aria-label") },
            )
            assertTrue(root.all(".as-activity-tab-count").isEmpty())
        }

    @Test
    fun aReleaseIsOnlyUsedInsteadWhileItWorks() =
        runTest {
            fun next(state: AcquisitionState) = acquisition("b", state, previousId = AcquisitionId("a"))
            val first = failed("a", keptReason = AcquisitionKeptReason.PRIVATE_TRACKER)
            open(next(AcquisitionState.DOWNLOADING), first)
            waitUntil { root.all(".as-download").size == 2 }
            assertEquals(listOf<String?>("Failed", "Downloading"), root.all("h3").map { it.textContent })
            assertContains(text(), "Another release is used instead")
            assertContains(text(), "Instead of a release that failed: The video is only a sample")

            composition?.dispose()
            open(next(AcquisitionState.FAILED), first)
            waitUntil { root.all(".as-download").size == 2 && root.all("h3").size == 1 }
            assertFalse("is used instead" in text())

            composition?.dispose()
            open(acquisition("c", AcquisitionState.DOWNLOADING, previousId = AcquisitionId("b")), next(AcquisitionState.FAILED), first)
            waitUntil { root.all(".as-download").size == 3 }
            root.all(".as-download").take(2).forEach { assertContains(it.textContent.orEmpty(), "Another release is used instead") }
            // Only the one that is used tells what was before it.
            assertEquals(
                listOf(2),
                root.all(".as-download").indices.filter {
                    "Instead of" in
                        root.all(".as-download")[it].textContent.orEmpty()
                },
            )
        }

    @Test
    fun anotherReleaseCanAlwaysBeChosenWhileThereIsNone() =
        runTest {
            hasSites()
            // The server doesn't look for one instead of a download that a person added with a link.
            open(
                acquisition("a", AcquisitionState.DOWNLOADING, isSuperseded = true),
                failed("b", keptReason = AcquisitionKeptReason.PRIVATE_TRACKER),
                acquisition("c", AcquisitionState.DOWNLOADING, previousId = AcquisitionId("b")),
            )
            waitUntil { root.all(".as-download").size == 3 }
            settle()

            suspend fun entries(name: String): List<String?> {
                button("More options for $name").click()
                waitUntil { root.all("[role=menuitem]").isNotEmpty() }
                val entries = root.all("[role=menuitem]").map { it.textContent?.trim() }
                button("More options for $name").click()
                waitUntil { root.all("[role=menuitem]").isEmpty() }
                return entries
            }
            assertEquals(listOf<String?>("Details", "Show releases", "Remove"), entries("Title a"))
            assertEquals(listOf<String?>("Details", "Remove"), entries("Title b"))
        }

    @Test
    fun releasesAreShownForTheSeasonThatFailed() =
        runTest {
            hasSites()
            val show =
                TvShow(MetadataId("title-a"), "Title a", tmdbId = 1, overview = "", firstAirDate = null, createdAt = Clock.System.now())
            val seasons = (1..2).map { TvSeason(MetadataId("season-$it"), "Season $it", "", it, airDate = null, tmdbId = null) }
            server.bodies["/api/media/title-a"] = json.encodeToString<MediaLookupResponse>(TvShowResponse(show, seasons))
            val episodes = (1..2).map { AcquisitionEpisode(MetadataId("e$it"), 2, it, null, AcquisitionItemState.WANTED) }
            open(
                acquisition("a", AcquisitionState.FAILED, episodes = episodes, otherRelease = OtherReleaseState.NOT_FOUND),
                libraries = listOf(library("shows", MediaKind.TV)),
            )
            waitUntil { buttons("Show releases for Title a").isNotEmpty() }
            button("Show releases for Title a").click()
            waitUntil { server.changes.any { "season-2" in it } }
            assertTrue(server.changes.any { "season-2" in it }, server.changes.toString())
        }

    @Test
    fun aRemovedDownloadIsNotShownAgainFromTheHistory() =
        runTest {
            val id = AcquisitionId("a")

            fun event(
                number: Int,
                kind: AcquisitionEventKind,
            ) = AcquisitionEvent(number, Clock.System.now(), kind, acquisitionId = id, title = "Title a")
            val failure = event(1, AcquisitionEventKind.FAILED)
            open(failed("a", OtherReleaseState.NOT_FOUND), events = listOf(failure))
            waitUntil { root.all(".as-download").size == 1 && "$QUEUE/history" in server.requests.joinToString() }
            choose("Title a", "Remove")
            val clients = json.decodeFromString<AcquisitionsResponse>(server.bodies.getValue(QUEUE)).clients
            server.beforeChange = {
                val events = listOf(event(2, AcquisitionEventKind.REMOVED), failure)
                server.bodies["$QUEUE/history"] = json.encodeToString(AcquisitionHistoryResponse(events))
                server.bodies[QUEUE] = json.encodeToString(AcquisitionsResponse(clients = clients))
            }
            var wasShown: Boolean? = null
            server.beforeAnswer = { path ->
                if (path == "$QUEUE/history") {
                    // Long enough to be seen.
                    delay(100)
                    wasShown = "Download failed" in text()
                }
            }
            root.all("dialog button").single { it.textContent == "Remove" }.click()
            waitUntil { root.all(".as-download").isEmpty() && wasShown != null }
            assertEquals(false, wasShown)
            assertFalse("Title a" in text())
        }

    @Test
    fun theFilesOfAFailedDownloadCanBeImported() =
        runTest {
            open(failed("own", keptReason = AcquisitionKeptReason.PRIVATE_TRACKER), tab = DownloadsTab.ALL, ownId = AcquisitionId("own"))
            waitUntil { buttons("More options for By hand").isNotEmpty() }
            choose("By hand", "Import into your library")
            assertEquals(1, root.all("dialog").size)
        }

    @Test
    fun anAutomaticDownloadIsRemovedTogetherWithItsMonitoring() =
        runTest {
            open(acquisition("a", AcquisitionState.DOWNLOADING, chosenBy = ChosenBy.SERVER))
            server.results["/api/wanted/monitoring"] = ""
            server.unknown = setOf("/api/wanted/title-a")
            waitUntil { buttons("More options for Title a").isNotEmpty() }
            choose("Title a", "Remove")
            assertContains(text(), "AnyStream will only suggest releases for this movie from now on.")
            root
                .all("dialog label")
                .single { "Stop monitoring" in it.textContent.orEmpty() }
                .querySelector("input")
                .unsafeCast<HTMLInputElement>()
                .click()
            waitUntil { "only suggest releases" !in text() }
            root.all("dialog button").single { it.textContent == "Remove" }.click()
            waitUntil { server.requests.any { it.endsWith("/api/wanted/monitoring") } }
            assertTrue(server.requests.indexOf("DELETE $QUEUE/a") < server.requests.indexOfLast { it.endsWith("/api/wanted/monitoring") })
            assertContains(server.changes.last(), "\"isMonitored\":false")
        }

    @Test
    fun aRemovedDownloadWhoseMovieStaysMonitoredSaysSo() =
        runTest {
            open(acquisition("a", AcquisitionState.DOWNLOADING, chosenBy = ChosenBy.SERVER))
            server.unknown = setOf("/api/wanted/title-a")
            server.refused = setOf("/api/wanted/monitoring")
            waitUntil { buttons("More options for Title a").isNotEmpty() }
            choose("Title a", "Remove")
            root.all("dialog label").single { "Stop monitoring" in it.textContent.orEmpty() }.click()
            waitUntil { "only suggest releases" !in text() }
            root.all("dialog button").single { it.textContent == "Remove" }.click()
            waitUntil { "The download was removed" in text() }
            assertContains(text(), "The download was removed, but AnyStream still looks for this movie")
            assertTrue("DELETE $QUEUE/a" in server.requests)
        }

    @Test
    fun theFilesOfABadReleaseAreRemovedWithIt() =
        runTest {
            open(failed("a", keptReason = AcquisitionKeptReason.PRIVATE_TRACKER))
            waitUntil { buttons("Remove Title a").isNotEmpty() }
            button("Remove Title a").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            val box = root.all("dialog input[type=checkbox]").single()
            assertTrue(box.asDynamic().checked as Boolean)
            assertContains(text(), "Also delete the downloaded files (2.0 GB)")
            assertFalse("stops looking" in text())
            box.click()
            waitUntil { "only removed from Home" in text() }
            box.click()
            waitUntil { buttons("Delete files").isNotEmpty() }
            button("Delete files").click()
            waitUntil { "DELETE $QUEUE/a" in server.requests }
            assertEquals("withFiles=true&block=false", server.queries.last())
        }

    @Test
    fun whatIsOnlyPartlyInTheLibraryIsNotDeletedByDefault() =
        runTest {
            open(failed("a", keptReason = AcquisitionKeptReason.PARTLY_IMPORTED))
            waitUntil { buttons("Remove Title a").isNotEmpty() }
            button("Remove Title a").click()
            waitUntil { root.all("dialog input[type=checkbox]").isNotEmpty() }
            assertFalse(
                root
                    .all("dialog input[type=checkbox]")
                    .single()
                    .asDynamic()
                    .checked as Boolean,
            )
        }

    @Test
    fun removingEndsTheSearchForAnotherRelease() =
        runTest {
            open(failed("a", OtherReleaseState.SEARCHING))
            waitUntil { root.all(".as-download").isNotEmpty() }
            choose("Title a", "Remove")
            assertContains(text(), "The server also stops looking for another release.")
            assertContains(text(), "None of its files stay in Home.")
            assertTrue(root.all("dialog input").isEmpty())
            root.all("dialog button").single { it.textContent == "Remove" }.click()
            waitUntil { "DELETE $QUEUE/a" in server.requests }
            assertEquals("withFiles=true&block=false", server.queries.last())
        }

    @Test
    fun usersWithLimitsAreToldWhereTheyCanSearch() =
        runTest {
            server.forbidden = setOf("/api/client-downloads")
            open(tab = DownloadsTab.SEARCH)
            waitUntil { "You can't use this search" in text() }
            assertContains(text(), "open its page")
            assertFalse("all downloads" in text())
        }

    @Test
    fun aDownloadThatWasAddedHereIsRemovedLater() =
        runTest {
            open(tab = DownloadsTab.ALL, ownId = AcquisitionId("own"))
            waitUntil { "By hand" in text() }
            choose("By hand", "Import into your library")
            assertContains(text(), "it's later removed from the download client")
            assertFalse("doesn't remove it" in text())
        }

    @Test
    fun aSecondClickChangesNothing() =
        runTest {
            val answered = CompletableDeferred<Unit>()
            server.beforeChange = { answered.await() }
            open(problem("a", AcquisitionReason.CLIENT_ERROR, AcquisitionAction.TRY_AGAIN), acquisition("b", AcquisitionState.DOWNLOADING))
            waitUntil { root.all(".as-download").size == 2 }
            button("Try again: Title a").click()
            waitUntil { button("Try again: Title a").hasAttribute("disabled") }
            assertTrue(button("Try again: Title a").hasAttribute("disabled"))
            assertFalse(button("Pause Title b").hasAttribute("disabled"))
            button("Try again: Title a").click()
            answered.complete(Unit)
            waitUntil { !button("Try again: Title a").hasAttribute("disabled") }
            assertFalse(button("Try again: Title a").hasAttribute("disabled"))
            assertEquals(1, server.requests.count { it == "POST $QUEUE/a/retry" })
        }

    @Test
    fun librariesThatDidNotLoadCanBeLoadedAgain() =
        runTest {
            open(libraries = listOf(movies, moreMovies))
            server.failures["GET $QUEUE/libraries"] = ""
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            enter(root.all("dialog input[type=text]").first(), "magnet:?xt=urn:btih:abc")
            chooseTitle(WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm"))
            waitUntil { "Couldn't load your libraries" in text() }
            button("Add").click()
            settle()
            // There is nothing to choose from yet.
            assertFalse("Choose the library" in text())
            assertContains(text(), "Couldn't load your libraries")
            assertTrue(server.changes.isEmpty())

            server.failures.clear()
            root.all("dialog button").single { it.textContent == "Try again" }.click()
            waitUntil { root.all("dialog select").isNotEmpty() }
            assertEquals(1, root.all("dialog select").size)
        }

    @Test
    fun withoutAnyLibraryNothingIsAdded() =
        runTest {
            open(libraries = emptyList())
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            enter(root.all("dialog input[type=text]").first(), "magnet:?xt=urn:btih:abc")
            chooseTitle(WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm"))
            waitUntil { "no library for movies" in text() }
            assertContains(text(), "There's no library for movies yet.")
            assertTrue(button("Add").hasAttribute("disabled"))
        }

    @Test
    fun aBrokenProviderIsNotTakenForAnEmptyResult() =
        runTest {
            open()
            server.bodies["/api/search"] = json.encodeToString(SearchResponse())
            server.failures["GET /api/wanted/lookup"] = json.encodeToString(AcquisitionError(AcquisitionProblem.PROVIDER_UNREACHABLE))
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[placeholder=Search]").isNotEmpty() }
            enter(root.all("dialog input[placeholder=Search]").single(), "Varn")
            waitUntil { "isn't responding" in text() }
            assertContains(text(), "Only titles on this server are shown. The metadata provider isn't responding.")

            server.failures.clear()
            val result = WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm")
            server.bodies["/api/wanted/lookup"] = json.encodeToString(WantedLookupResponse(listOf(result)))
            root.all("dialog button").single { it.textContent == "Try again" }.click()
            waitUntil { root.all(".as-title-result").isNotEmpty() }
            assertFalse("isn't responding" in text())
        }

    @Test
    fun usersWithAnAgeLimitAreNotToldAboutTheProvider() =
        runTest {
            open()
            server.bodies["/api/search"] = json.encodeToString(SearchResponse())
            server.forbidden = setOf("/api/wanted/lookup")
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[placeholder=Search]").isNotEmpty() }
            enter(root.all("dialog input[placeholder=Search]").single(), "Varn")
            waitUntil { "Nothing found" in text() }
            assertContains(text(), "Nothing found")
            assertFalse("Only titles on this server" in text())
        }

    @Test
    fun theKeyboardStaysWhereSomethingWasChosen() =
        runTest {
            open()
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            chooseTitle(WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm"))
            assertEquals("Choose another title", document.activeElement?.getAttribute("aria-label"))
            button("Choose another title").click()
            waitUntil { root.all("dialog input[placeholder=Search]").isNotEmpty() }
            settle(50)
            assertEquals("Search", document.activeElement?.getAttribute("placeholder"))
        }

    @Test
    fun aReplacedFileIsRestoredFromTheHistory() =
        runTest {
            val event = AcquisitionEvent(
                id = 1,
                happenedAt = Instant.fromEpochSeconds(0),
                kind = AcquisitionEventKind.REPLACED,
                metadataId = MetadataId("movie"),
                title = "Varnholm",
                recycledFileId = RecycledFileId("old"),
            )
            open(tab = DownloadsTab.HISTORY, events = listOf(event))
            waitUntil { buttons("Restore the replaced file of Varnholm").isNotEmpty() }
            button("Restore the replaced file of Varnholm").click()
            waitUntil { "POST $QUEUE/recycled/old/restore" in server.requests }
            assertContains(server.requests, "POST $QUEUE/recycled/old/restore")
            waitUntil { "File restored" in text() }
            assertContains(text(), "File restored")
        }

    @Test
    fun aFileThatSomebodyHasAddedIsNamedBeforeARestore() =
        runTest {
            val event = AcquisitionEvent(
                id = 1,
                happenedAt = Instant.fromEpochSeconds(0),
                kind = AcquisitionEventKind.REPLACED,
                title = "Varnholm",
                recycledFileId = RecycledFileId("old"),
            )
            val files = FilesInTheWay(listOf(FileInTheWay(0, "my recording.mkv", sizeBytes = 5, modifiedAt = 7)))
            open(tab = DownloadsTab.HISTORY, events = listOf(event))
            server.bodies["$QUEUE/recycled/old/files-in-the-way"] = json.encodeToString(files)
            waitUntil { buttons("Restore the replaced file of Varnholm").isNotEmpty() }
            button("Restore the replaced file of Varnholm").click()
            waitUntil { "my recording.mkv" in text() }
            assertFalse("POST $QUEUE/recycled/old/restore" in server.requests)
            button("Replace").click()
            waitUntil { "File restored" in text() }
            assertEquals(files, json.decodeFromString<FilesInTheWay>(server.changes.last()))
        }

    @Test
    fun aBrokenRestoreSaysWhy() =
        runTest {
            val event = AcquisitionEvent(
                id = 1,
                happenedAt = Instant.fromEpochSeconds(0),
                kind = AcquisitionEventKind.REPLACED,
                title = "Varnholm",
                recycledFileId = RecycledFileId("old"),
            )
            server.failures["POST $QUEUE/recycled/old/restore"] = json.encodeToString(AcquisitionError(AcquisitionProblem.FILE_IN_USE))
            open(tab = DownloadsTab.HISTORY, events = listOf(event))
            waitUntil { buttons("Restore the replaced file of Varnholm").isNotEmpty() }
            button("Restore the replaced file of Varnholm").click()
            waitUntil { "being played" in text() }
            assertContains(text(), "The file is being played. Try again later.")
        }

    @Test
    fun filesAreAssignedToEpisodes() =
        runTest {
            open(
                problem(
                    id = "a",
                    reason = AcquisitionReason.FILES_UNCLEAR,
                    action = AcquisitionAction.ASSIGN_FILES,
                    episodes = listOf(AcquisitionEpisode(MetadataId("e1"), 1, 1)),
                ),
            )
            val files = listOf("Part 1.mkv", "Part 2.mkv", "Info.txt").mapIndexed { index, name ->
                val kind = if (name.endsWith("mkv")) AcquisitionFileKind.VIDEO else AcquisitionFileKind.OTHER
                AcquisitionFile(index, "Show/$name", sizeBytes = 1, kind = kind, canAssign = true)
            }
            val episodes = (1..3).map { AcquisitionEpisode(MetadataId("e$it"), 1, it) }
            server.bodies["$QUEUE/a/files"] = json.encodeToString(AcquisitionFilesResponse(files, episodes))
            server.results["$QUEUE/a/files"] = json.encodeToString(AcquisitionFilesResponse(files, episodes))
            waitUntil { root.all(".as-download").isNotEmpty() }
            button("Assign files: Title a").click()
            waitUntil { root.all("dialog select").size == 2 }
            assertTrue(button("Save").hasAttribute("disabled"))
            assertFalse("Info.txt" in text())
            assertEquals(1, buttons("Assign in order").size)

            select("Season of Show/Part 1.mkv", 1)
            select("Episode of Show/Part 1.mkv", 1)
            button("Assign the rest in order").click()
            waitUntil { root.all("dialog select").size == 4 }
            button("Save").click()
            waitUntil { server.changes.isNotEmpty() }
            val sent = json.decodeFromString<AssignFilesBody>(server.changes.single())
            assertEquals(
                mapOf(0 to listOf(MetadataId("e2")), 1 to listOf(MetadataId("e3"))),
                sent.files.associate { it.index to it.metadataIds },
            )
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun anotherMovieFileCannotBeChosenWhileItIsSaved() =
        runTest {
            open(problem(id = "a", reason = AcquisitionReason.FILES_UNCLEAR, action = AcquisitionAction.ASSIGN_FILES))
            val files = listOf("Part 1.mkv", "Part 2.mkv").mapIndexed { index, name ->
                AcquisitionFile(index, name, sizeBytes = 1, kind = AcquisitionFileKind.VIDEO, canAssign = true)
            }
            server.bodies["$QUEUE/a/files"] = json.encodeToString(AcquisitionFilesResponse(files))
            server.refused = setOf("$QUEUE/a/files")
            val answered = CompletableDeferred<Unit>()
            server.beforeChange = { answered.await() }
            waitUntil { root.all(".as-download").isNotEmpty() }
            button("Assign files: Title a").click()

            fun options() = root.all("dialog input[type=radio]")
            waitUntil { options().size == 2 }
            options().first().click()
            waitUntil { !button("Save").hasAttribute("disabled") }
            button("Save").click()
            waitUntil { server.changes.isNotEmpty() && options().all { it.hasAttribute("disabled") } }
            assertEquals(listOf(true, true), options().map { it.hasAttribute("disabled") })
            val sent = json.decodeFromString<AssignFilesBody>(server.changes.single())
            assertEquals(listOf(0), sent.files.filter { it.metadataIds.isNotEmpty() }.map { it.index })

            answered.complete(Unit)
            waitUntil { options().none { it.hasAttribute("disabled") } }
            assertEquals(listOf(false, false), options().map { it.hasAttribute("disabled") })
        }

    @Test
    fun titlesThatOnlyTheServerKnowsAreListedWhenItIsSlow() =
        runTest {
            open()
            val movie = Movie(
                id = MetadataId("known"),
                title = "Varnholm",
                overview = "",
                tmdbId = 1,
                imdbId = null,
                runtime = 100.minutes,
                releaseDate = null,
                createdAt = Instant.fromEpochSeconds(0),
                contentRating = null,
            )
            val answered = CompletableDeferred<Unit>()
            server.beforeAnswer = { if (it == "/api/search") answered.await() }
            server.bodies["/api/search"] = json.encodeToString(SearchResponse(movies = listOf(movie)))
            val other = WantedLookupResult("tmdb:movie:2", MediaKind.MOVIE, "Varnholm 2")
            server.bodies["/api/wanted/lookup"] = json.encodeToString(WantedLookupResponse(listOf(other)))
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[placeholder=Search]").isNotEmpty() }
            enter(root.all("dialog input[placeholder=Search]").single(), "Varn")
            waitUntil { "GET /api/wanted/lookup" in server.requests }
            settle()
            answered.complete(Unit)
            waitUntil { root.all(".as-title-result").size == 2 }
            assertEquals(2, root.all(".as-title-result").size)
        }

    @Test
    fun titlesOfTheServerDoNotWaitForTheProvider() =
        runTest {
            open()
            val movie = Movie(
                id = MetadataId("known"),
                title = "Varnholm",
                overview = "",
                tmdbId = 1,
                imdbId = null,
                runtime = 100.minutes,
                releaseDate = null,
                createdAt = Instant.fromEpochSeconds(0),
                contentRating = null,
            )
            server.bodies["/api/search"] = json.encodeToString(SearchResponse(movies = listOf(movie)))
            val answered = CompletableDeferred<Unit>()
            server.beforeAnswer = { if (it == "/api/wanted/lookup") answered.await() }
            val other = WantedLookupResult("tmdb:movie:2", MediaKind.MOVIE, "Varnholm 2")
            server.bodies["/api/wanted/lookup"] = json.encodeToString(WantedLookupResponse(listOf(other)))
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[placeholder=Search]").isNotEmpty() }
            enter(root.all("dialog input[placeholder=Search]").single(), "Varn")
            waitUntil { root.all(".as-title-result").isNotEmpty() }
            assertEquals(1, root.all(".as-title-result").size)
            assertContains(text(), "Searching…")
            answered.complete(Unit)
            waitUntil { root.all(".as-title-result").size == 2 }
            assertEquals(2, root.all(".as-title-result").size)
            assertFalse("Searching…" in text())
        }

    @Test
    fun aReleaseThatWasBlockedIsAddedWithAHint() =
        runTest {
            open()
            val blocked = acquisition("a", AcquisitionState.SENDING, blockedReason = AcquisitionReason.DANGEROUS_FILE)
            server.results[QUEUE] = json.encodeToString(blocked)
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            enter(root.all("dialog input[type=text]").first(), "magnet:?xt=urn:btih:abc")
            chooseTitle(WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm", metadataId = MetadataId("movie"), hasFiles = true))
            button("Add").click()
            waitUntil { "blocked before" in document.body!!.textContent.orEmpty() }
            assertContains(document.body!!.textContent.orEmpty(), "This release was blocked before: ")
        }

    @Test
    fun aHistoryThatDidNotLoadIsNotHidden() =
        runTest {
            server.failures["GET $QUEUE/history"] = ""
            open()
            waitUntil { "History" in tabs() }
            assertContains(tabs(), "History")
        }

    @Test
    fun aTitleThatTheServerDoesNotHaveIsAddedFirst() =
        runTest {
            open()
            server.results["/api/wanted"] = json.encodeToString(WantedTitleInfo(MetadataId("new")))
            server.results[QUEUE] = json.encodeToString(acquisition("a", AcquisitionState.SENDING))
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            enter(root.all("dialog input[type=text]").first(), "magnet:?xt=urn:btih:abc")
            chooseTitle(WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm", year = 2019))
            // Nothing is added before the user confirms it, and one library is no choice.
            assertTrue(server.changes.isEmpty())
            assertTrue(root.all("dialog select").isEmpty())

            button("Add").click()
            waitUntil { server.changes.size == 2 }
            assertEquals(listOf("POST /api/wanted", "POST $QUEUE"), server.requests.filter { it.startsWith("POST") })
            val wanted = json.decodeFromString<AddWantedBody>(server.changes[0])
            assertEquals("tmdb:movie:1", wanted.remoteId)
            assertEquals(movies.id, wanted.version.libraryId)
            val sent = json.decodeFromString<AddAcquisitionBody>(server.changes[1])
            assertEquals(MetadataId("new"), sent.target.metadataId)
            assertEquals("magnet:?xt=urn:btih:abc", sent.link)
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun theLibraryIsOnlyAskedForWhenTheServerCannotTellIt() =
        runTest {
            open(libraries = listOf(movies, moreMovies))
            server.failures["POST $QUEUE"] = json.encodeToString(AcquisitionError(AcquisitionProblem.LIBRARY_REQUIRED))
            waitUntil { buttons("Add download").isNotEmpty() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            enter(root.all("dialog input[type=text]").first(), "magnet:?xt=urn:btih:abc")
            chooseTitle(
                WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm", metadataId = MetadataId("movie"), hasFiles = true),
            )
            assertTrue(root.all("dialog select").isEmpty())
            button("Add").click()
            waitUntil { root.all("dialog select").isNotEmpty() }
            assertContains(text(), "Choose the library for this title.")

            server.failures.clear()
            server.results[QUEUE] = json.encodeToString(acquisition("a", AcquisitionState.SENDING))
            val select = root.all("dialog select").single() as HTMLSelectElement
            select.selectedIndex = 1
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            settle(50)
            button("Add").click()
            waitUntil { server.changes.size == 2 }
            assertEquals(moreMovies.id, json.decodeFromString<AddAcquisitionBody>(server.changes.last()).target.libraryId)
        }

    @Test
    fun aDownloadThatWasAddedByHandIsImported() =
        runTest {
            open(tab = DownloadsTab.ALL)
            // It was added elsewhere.
            waitUntil { buttons("Other downloads (1)").isNotEmpty() }
            button("Other downloads (1)").click()
            waitUntil { "By hand" in text() }
            val path = "/api/client-downloads/home/by-hand/import"
            server.results[path] = json.encodeToString(acquisition("a", AcquisitionState.CHECKING))
            choose("By hand", "Import into your library")
            assertContains(text(), "The server doesn't remove it from the download client.")
            assertTrue(button("Import").hasAttribute("disabled"))
            chooseTitle(WantedLookupResult("tmdb:movie:1", MediaKind.MOVIE, "Varnholm", metadataId = MetadataId("movie")))
            button("Import").click()
            waitUntil { "POST $path" in server.requests }
            assertEquals(MetadataId("movie"), json.decodeFromString<ImportDownloadBody>(server.changes.last()).target.metadataId)
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun removingKeepsTheFilesUnlessTheyAreChosen() =
        runTest {
            open(acquisition("a", AcquisitionState.DOWNLOADING))
            waitUntil { root.all(".as-download").isNotEmpty() }
            choose("Title a", "Remove")
            val boxes = root.all("dialog input[type=checkbox]")
            // The files, and whether the release is blocked.
            assertEquals(2, boxes.size)
            assertTrue(boxes.none { it.asDynamic().checked as Boolean })
            root.all("dialog button").single { it.textContent == "Remove" }.click()
            waitUntil { "DELETE $QUEUE/a" in server.requests }
            assertContains(server.requests, "DELETE $QUEUE/a")
        }
}
