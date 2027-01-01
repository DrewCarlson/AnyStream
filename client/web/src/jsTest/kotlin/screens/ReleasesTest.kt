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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.settings.press
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.ProviderProblem
import anystream.models.QualityProfileId
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionEvent
import anystream.models.api.AcquisitionHistoryResponse
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AddWantedBody
import anystream.models.api.BlockedRelease
import anystream.models.api.BlockedReleasesResponse
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.ClientStatus
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FoundRelease
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MonitoringPreview
import anystream.models.api.MovieResponse
import anystream.models.api.PresentFileInfo
import anystream.models.api.PresentFilesResponse
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.RefusedRelease
import anystream.models.api.ReleaseLocation
import anystream.models.api.ReleaseScore
import anystream.models.api.ReleaseScorePart
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchResponse
import anystream.models.api.SearchableProvider
import anystream.models.api.SearchableProvidersResponse
import anystream.models.api.SearchedProvider
import anystream.models.api.SearchedProviderState
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedLookupResponse
import anystream.models.api.WantedLookupResult
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.presentation.releases.ManualSearchSession
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.requests.NewTitleScreenPresenter
import anystream.presentation.requests.NewTitleScreenProps
import anystream.presentation.requests.RequestReleasesPresenter
import anystream.presentation.requests.TitleStatusPresenter
import anystream.presentation.settings.things.FakeSites
import anystream.routing.newTitleAddress
import anystream.settle
import anystream.util.RecentSearches
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val QUEUE = "/api/acquisitions"
private const val SEARCHES = "/api/releases/searches"
private const val LOOKUP = "/api/wanted/lookup"

/** Searching releases, and adding titles that aren't in a library. */
class ReleasesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val address = window.location.href
    private val server = FakeServer()
    private val router = FakeRouter()
    private val epoch = Instant.fromEpochSeconds(0)
    private val movie = movie("movie")
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        RecentSearches(UserId("user")).clear()
        window.history.replaceState(null, "", address)
    }

    private fun movie(id: String) =
        Movie(
            id = MetadataId(id),
            title = "Varnholm",
            overview = "",
            tmdbId = 1,
            imdbId = null,
            runtime = 100.minutes,
            releaseDate = null,
            createdAt = epoch,
            contentRating = null,
        )

    private fun acquisition(id: String) =
        AcquisitionInfo(
            id = AcquisitionId(id),
            protocol = DownloadProtocol.TORRENT,
            metadataId = movie.id,
            title = movie.title,
            state = AcquisitionState.DOWNLOADING,
            releaseTitle = "Varnholm.2020-$id",
            createdAt = epoch,
        )

    private fun answer(
        permissions: Set<Permission> = setOf(Permission.ManageTorrents),
        acquisitions: List<AcquisitionInfo> = emptyList(),
        events: List<AcquisitionEvent> = emptyList(),
        sites: List<String> = listOf("a", "b"),
    ) {
        val client =
            ClientStatus(DownloadClientId("home"), "Home", DownloadClientType.QBITTORRENT, DownloadProtocol.TORRENT, isWorking = true)
        val library = DownloadLibrary(LibraryId("movies"), "Movies", MediaKind.MOVIE, isSetUp = true)
        val providers = sites.map { SearchableProvider(ReleaseProviderId(it), "Site $it", DownloadProtocol.TORRENT) }
        val profiles = listOf(
            QualityProfileInfo(QualityProfileId("hd"), "1080p", isDefault = true),
            QualityProfileInfo(QualityProfileId("uhd"), "2160p"),
        )
        server.bodies[QUEUE] = json.encodeToString(AcquisitionsResponse(acquisitions, listOf(client)))
        server.bodies["$QUEUE/libraries"] = json.encodeToString(DownloadLibrariesResponse(listOf(library)))
        server.bodies["$QUEUE/history"] = json.encodeToString(AcquisitionHistoryResponse(events))
        server.bodies["/api/client-downloads"] = json.encodeToString(ClientDownloadsResponse(listOf(client)))
        server.bodies["/api/releases/providers"] = json.encodeToString(SearchableProvidersResponse(providers))
        server.bodies["/api/quality-profiles"] = json.encodeToString(QualityProfilesResponse(profiles))
        server.bodies["/api/media/movie"] = json.encodeToString<MediaLookupResponse>(MovieResponse(movie))
        server.session.writePermissions(permissions)
    }

    private fun release(
        id: String,
        vararg reasons: RefusalReason,
        canDownload: Boolean = true,
        sizeBytes: Long = 4_000_000_000,
        filesToConfirm: List<MediaLinkId> = emptyList(),
    ) = FoundRelease(
        id = id,
        title = "Varnholm.2020.1080p-$id",
        protocol = DownloadProtocol.TORRENT,
        locations = listOf(ReleaseLocation(ReleaseProviderId("a"), "Site a", detailsUrl = "https://site.test/$id")),
        sizeBytes = sizeBytes,
        filesToConfirm = filesToConfirm,
        languages = listOf("eng"),
        seeders = 12,
        quality = "1080p $id",
        refusals = reasons.map { Refusal(it) },
        canDownload = canDownload,
    )

    private fun search(
        vararg releases: FoundRelease,
        a: SearchedProviderState = SearchedProviderState.DONE,
        b: SearchedProviderState = SearchedProviderState.DONE,
        problem: ProviderProblem? = null,
        files: List<PresentFileInfo>? = null,
    ) = json.encodeToString(
        ReleaseSearchInfo(
            id = ReleaseSearchId("s"),
            target = AcquisitionTarget(movie.id),
            isRunning = SearchedProviderState.RUNNING in listOf(a, b),
            startedAt = Clock.System.now(),
            expiresAt = Clock.System.now() + 1.hours,
            providers = listOf(
                SearchedProvider(ReleaseProviderId("a"), "Site a", a),
                SearchedProvider(ReleaseProviderId("b"), "Site b", b, problem = problem),
            ),
            releases = releases.toList(),
            files = files,
        ),
    )

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    private suspend fun openTitle() {
        val presenter = MediaScreenPresenter(server.client)
        val props = MediaScreenProps(movie.id, WatchedChanges(server.client, MainScope()))
        show { MediaScreen(presenter.model(props)) }
        waitUntil { root.all(".as-media-play").isNotEmpty() }
    }

    /** On the page of a movie without files. */
    private suspend fun openReleases() {
        openTitle()
        root.all(".as-media-play").single { it.textContent == "Show releases" }.click()
        waitUntil { root.all("dialog").isNotEmpty() }
    }

    private fun text() = root.textContent.orEmpty()

    private fun buttons(name: String) =
        root.all("button").filter { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private fun button(name: String) = buttons(name).single()

    private suspend fun enter(
        field: HTMLElement,
        value: String,
    ) {
        field.asDynamic().value = value
        field.dispatchEvent(Event("input", EventInit(bubbles = true)))
        settle(50)
    }

    private suspend fun choose(entry: String) {
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent?.trim() == entry }.click()
    }

    @Test
    fun resultsAreUsableWhileASlowSiteIsSearched() =
        runTest {
            answer()
            server.results[SEARCHES] = search(a = SearchedProviderState.RUNNING, b = SearchedProviderState.RUNNING)
            server.bodies["$SEARCHES/s"] = search(release("best"), b = SearchedProviderState.RUNNING)
            openReleases()
            waitUntil { "Searching 2 sites" in text() }
            assertContains(text(), "Searching 2 sites")
            waitUntil { root.all(".as-release.is-primary").isNotEmpty() }
            assertContains(text(), "1 of 2 sites finished · Waiting for Site b")
            assertTrue(buttons("Search again").isEmpty())

            server.bodies["$SEARCHES/s"] = search(release("best"), b = SearchedProviderState.FAILED, problem = ProviderProblem.TOO_SLOW)
            waitUntil { "Site b: The site took too long to answer" in text() }
            assertContains(text(), "1 of 2 sites searched")
            assertEquals(1, buttons("Search again").size)

            server.results["$SEARCHES/s/download"] = json.encodeToString(acquisition("new"))
            root.all(".as-release.is-primary .as-btn-primary").single().click()
            waitUntil { root.all("dialog").isEmpty() }
            val body = json.decodeFromString<DownloadReleaseBody>(server.changes.last { "releaseId" in it })
            assertEquals(DownloadReleaseBody("best"), body)
        }

    @Test
    fun aClosedDialogStopsTheSearch() =
        runTest {
            answer()
            val running = search(a = SearchedProviderState.RUNNING)
            server.results[SEARCHES] = running
            server.bodies["$SEARCHES/s"] = running
            openReleases()
            waitUntil { "sites finished" in text() }
            button("Close").click()
            waitUntil { "DELETE $SEARCHES/s" in server.requests }
            assertContains(server.requests, "DELETE $SEARCHES/s")
        }

    @Test
    fun onlyAPersonDownloadsWhatIsNotSuitable() =
        runTest {
            answer()
            server.results[SEARCHES] = search(
                release("small", RefusalReason.TOO_SMALL, RefusalReason.TOO_FEW_SEEDERS),
                release("virus", RefusalReason.TOO_SMALL, RefusalReason.DANGEROUS_FILE, canDownload = false),
            )
            openReleases()
            waitUntil { "Not suitable (2)" in text() }
            assertContains(text(), "No suitable releases")
            // Only the first reason, and no quick way to download it.
            assertFalse("It has too few seeders" in text())
            assertTrue(root.all(".as-release .as-iconbtn, .as-release .as-btn-primary").isEmpty())

            root.all(".as-release-main")[1].click()
            waitUntil { root.all("dialog").size == 2 }
            assertContains(text(), "Varnholm.2020.1080p-virus")
            assertTrue(buttons("Download anyway").isEmpty())
            root
                .all("dialog")
                .last()
                .all("button")
                .single { it.textContent == "Close" }
                .click()
            waitUntil { root.all("dialog").size == 1 }

            root.all(".as-release-main")[0].click()
            waitUntil { "It has too few seeders" in text() }
            server.failures["POST $SEARCHES/s/download"] =
                json.encodeToString(AcquisitionError(AcquisitionProblem.RELEASE_NOT_LOADED, providerProblem = ProviderProblem.NOT_FOUND))
            button("Download anyway").click()
            waitUntil { "Try another release." in text() }
            assertContains(text(), "The site doesn't have the release anymore. Try another release.")
            assertTrue(json.decodeFromString<DownloadReleaseBody>(server.changes.last()).ignoresRefusals)
        }

    @Test
    fun aFileIsNamedBeforeItIsReplaced() =
        runTest {
            answer()
            val file = PresentFileInfo(MediaLinkId("f"), "my recording.mkv", isOwn = true, sizeBytes = 5, modifiedAt = 7)
            server.results[SEARCHES] =
                search(release("a", RefusalReason.FILE_NOT_BOUND, filesToConfirm = listOf(file.id)), files = listOf(file))
            openReleases()
            waitUntil { root.all(".as-release.is-primary").isNotEmpty() }
            assertContains(text(), "This title has a file that the server didn't add.")
            assertFalse("Not suitable" in text())
            root.all(".as-release.is-primary .as-btn-primary").single().click()
            waitUntil { root.all("dialog").size == 2 }
            assertContains(text(), "my recording.mkv")
            assertTrue(server.changes.none { "releaseId" in it })
            server.results["$SEARCHES/s/download"] = json.encodeToString(acquisition("new"))
            button("Download and replace").click()
            waitUntil { root.all("dialog").isEmpty() }
            val body = json.decodeFromString<DownloadReleaseBody>(server.changes.last { "releaseId" in it })
            assertEquals(DownloadReleaseBody("a", replacedFiles = listOf(file)), body)
        }

    @Test
    fun oneOfSeveralFilesIsChosen() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("a"))
            openReleases()
            waitUntil { root.all(".as-release.is-primary").isNotEmpty() }
            val download = root.all(".as-release.is-primary .as-btn-primary").single()
            server.conflicts["POST $SEARCHES/s/download"] = json.encodeToString(FakeSites.files)
            download.focus()
            download.click()
            waitUntil { root.all("dialog").size == 2 }
            assertContains(text(), "There are 3 files for Varnholm.2020.1080p-a.")
            assertContains(text(), "Varnholm.2020.2160p.WEB-DL-FOX16.0 GB")
            assertEquals("https://site.test/a", root.all(".as-file-choice a").single().getAttribute("href"))
            // None of them is downloaded by accident.
            assertEquals("H2", document.activeElement?.tagName)
            root.all("dialog").last().press("Escape")
            waitUntil { root.all("dialog").size == 1 }
            assertEquals(1, server.changes.count { "releaseId" in it })

            server.conflicts["POST $SEARCHES/s/download"] = json.encodeToString(FakeSites.files)
            server.results["$SEARCHES/s/download"] = json.encodeToString(acquisition("new"))
            root.all(".as-release.is-primary .as-btn-primary").single().click()
            waitUntil { root.all("dialog").size == 2 }
            root.all(".as-file-choice .as-thing-main")[1].click()
            waitUntil { root.all("dialog").isEmpty() }
            val body = json.decodeFromString<DownloadReleaseBody>(server.changes.last { "releaseId" in it })
            assertEquals(DownloadReleaseBody("a", fileId = "b"), body)
        }

    @Test
    fun noReleaseIsRecommendedWhenTheFileIsAsGood() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("a", RefusalReason.FILE_AS_GOOD), release("b", RefusalReason.FILE_AS_GOOD))
            openReleases()
            waitUntil { "No release is better than your file." in text() }
            assertEquals(2, root.all(".as-release").size)
            assertTrue(root.all(".as-release .as-btn-primary").isEmpty())
        }

    @Test
    fun aClosedDialogStillTellsThatNothingWasDownloaded() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("a"))
            openReleases()
            waitUntil { root.all(".as-release.is-primary").isNotEmpty() }
            server.conflicts["POST $SEARCHES/s/download"] = json.encodeToString(FakeSites.files)
            val gate = CompletableDeferred<Unit>()
            server.beforeChange = { gate.await() }
            root.all(".as-release.is-primary .as-btn-primary").single().click()
            waitUntil { server.changes.any { "releaseId" in it } }
            root.all("dialog").single().press("Escape")
            waitUntil { root.all("dialog").isEmpty() }
            gate.complete(Unit)
            waitUntil { "Nothing was downloaded, as a file has to be chosen." in text() }
        }

    @Test
    fun theManualSearchAsksForTheFileInFrontOfItsDialog() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("a"))
            var added: AcquisitionInfo? = null
            val session = ManualSearchSession()
            show { ManualSearch(session, canConfigure = true, onAdded = { added = it }) }
            waitUntil { root.all("[aria-label='Search for']").isNotEmpty() }
            enter(root.all("[aria-label='Search for']").single(), "varnholm")
            button("Search").click()
            waitUntil { root.all(".as-release").isNotEmpty() }
            root.all(".as-release > button").last().click()
            waitUntil { root.all("dialog").size == 1 }
            server.conflicts["POST $SEARCHES/s/download"] = json.encodeToString(FakeSites.files)
            val submit = root.all("dialog [type=submit]").single()
            submit.focus()
            submit.click()
            waitUntil { root.all("dialog").size == 2 }
            assertEquals<String?>("Which file?", root.all("dialog").last().getAttribute("aria-label"))
            root
                .all("dialog")
                .last()
                .all("button")
                .single { it.textContent == "Cancel" }
                .click()
            waitUntil { root.all("dialog").size == 1 && document.activeElement?.getAttribute("type") == "submit" }
            // Everything can be tried again.
            assertEquals<Any?>(submit, document.activeElement)
            assertFalse(submit.hasAttribute("disabled"))
            assertNull(added)

            server.conflicts["POST $SEARCHES/s/download"] = json.encodeToString(FakeSites.files)
            server.results["$SEARCHES/s/download"] = json.encodeToString(acquisition("new"))
            root.all("dialog [type=submit]").single().click()
            waitUntil { root.all("dialog").size == 2 }
            root.all(".as-file-choice .as-thing-main").first().click()
            waitUntil { added != null && root.all("dialog").isEmpty() }
            assertEquals("a", json.decodeFromString<DownloadReleaseBody>(server.changes.last { "releaseId" in it }).fileId)
            assertEquals(0, root.all("dialog").size)
        }

    @Test
    fun aRefusalOnlyCountsForTheSeasonThatWasChosen() =
        runTest {
            answer()
            val library = DownloadLibrary(LibraryId("shows"), "Shows", MediaKind.TV, isSetUp = true)
            server.bodies["$QUEUE/libraries"] = json.encodeToString(DownloadLibrariesResponse(listOf(library)))
            server.results["$QUEUE/present-files"] = json.encodeToString(PresentFilesResponse())
            val harbor = TvShow(MetadataId("show"), "Harbor", 1, "", firstAirDate = null, createdAt = epoch)
            val seasons = listOf(1, 2).map { TvSeason(MetadataId("s$it"), "Season $it", "", it, airDate = null, tmdbId = null) }
            server.bodies["/api/media/show"] = json.encodeToString<MediaLookupResponse>(TvShowResponse(harbor, seasons))
            val found = WantedLookupResult("tmdb:tv:1", MediaKind.TV, "Harbor", metadataId = harbor.id, hasFiles = true)
            server.bodies[LOOKUP] = json.encodeToString(WantedLookupResponse(listOf(found)))
            server.results[SEARCHES] = search(release("a"))
            val refused = RefusedRelease(release("a", RefusalReason.OTHER_EPISODE))
            server.failures["POST $SEARCHES/s/download"] =
                json.encodeToString(AcquisitionError(AcquisitionProblem.RELEASE_REFUSED, refused = refused))
            val session = ManualSearchSession()
            show { ManualSearch(session, canConfigure = true, onAdded = {}) }
            waitUntil { root.all("[aria-label='Search for']").isNotEmpty() }
            enter(root.all("[aria-label='Search for']").single(), "harbor")
            button("Search").click()
            waitUntil { root.all(".as-release").isNotEmpty() }
            root.all(".as-release > button").last().click()
            waitUntil { root.all("dialog input[placeholder=Search]").isNotEmpty() }
            enter(root.all("dialog input[placeholder=Search]").single(), "Harbor")
            waitUntil { root.all(".as-title-result").isNotEmpty() }
            root.all(".as-title-result").first().click()
            waitUntil { root.all("dialog select").isNotEmpty() }

            fun submit() = root.all("dialog [type=submit]").single()

            suspend fun chooseSeason(index: Int) {
                val select = root.all("dialog select").first()
                select.asDynamic().selectedIndex = index
                select.dispatchEvent(Event("change", EventInit(bubbles = true)))
                settle(50)
                waitUntil { !submit().hasAttribute("disabled") }
            }
            chooseSeason(1)
            submit().click()
            waitUntil { submit().textContent == "Download anyway" }
            assertEquals<String?>("Download anyway", submit().textContent)

            chooseSeason(2)
            assertEquals<String?>("Download", submit().textContent)
            assertTrue(root.all("dialog .as-release-reasons").isEmpty())
            submit().click()
            waitUntil { server.changes.count { "releaseId" in it } == 2 }
            val body = json.decodeFromString<DownloadReleaseBody>(server.changes.last { "releaseId" in it })
            assertEquals(MetadataId("s2"), body.target?.metadataId)
            assertFalse(body.ignoresRefusals)
        }

    @Test
    fun theFullNameAndLanguagesOfAReleaseAreShown() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("a"))
            openReleases()
            waitUntil { root.all(".as-release").isNotEmpty() }
            assertEquals<String?>("Varnholm.2020.1080p-a", root.all(".as-release-name").single().textContent)
            assertContains(
                root
                    .all(".as-release-main")
                    .single()
                    .textContent
                    .orEmpty(),
                "English",
            )
        }

    @Test
    fun releasesAreSortedAtOnce() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("a", sizeBytes = 1), release("b", sizeBytes = 3), release("c", sizeBytes = 2))
            openReleases()
            waitUntil { shownReleases().size == 3 }
            // It only waits for new ones.
            root.all(".as-release-list").first().dispatchEvent(MouseEvent("mousemove", MouseEventInit(bubbles = true)))
            val select = root.all("[aria-label='Sort by']").single()
            select.asDynamic().selectedIndex = 2
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            settle(100)
            assertEquals(listOf<String?>("b", "c", "a"), shownReleases())
            assertTrue(root.all(".as-release.is-primary").isEmpty())
            button("Smallest first").click()
            settle(100)
            assertEquals(listOf<String?>("a", "c", "b"), shownReleases())
        }

    @Test
    fun withoutSitesALinkIsStillAdded() =
        runTest {
            answer(sites = emptyList())
            openTitle()
            settle()
            assertEquals(listOf<String?>("Add download"), root.all(".as-media-play").map { it.textContent })
        }

    @Test
    fun nothingAboutVersionsIsShownForOne() =
        runTest {
            answer()
            val first = WantedVersion(WantedVersionId("v"), LibraryId("movies"))
            server.bodies["/api/wanted/movie"] = json.encodeToString(WantedTitleInfo(movie.id, versions = listOf(first)))
            openTitle()
            settle()
            assertFalse("ersion" in text())
            root.all(".as-media-actions [aria-haspopup=menu]").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            assertEquals(1, root.all("[role=menuitem]").count { it.textContent?.trim() == "Change policy" })
            choose("Add another version")
            waitUntil { root.all("dialog select").isNotEmpty() }
            assertFalse("Quality" in root.all("dialog").single().textContent!!)
            server.results["/api/wanted/movie"] = json.encodeToString(WantedTitleInfo(movie.id, versions = listOf(first, first)))
            button("Add").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertContains(server.changes.last(), "\"label\":\"2160p\"")
        }

    private fun openSearch(permissions: Set<Permission>) {
        answer(permissions)
        server.bodies["/api/search"] = json.encodeToString(SearchResponse())
        window.history.replaceState(null, "", "/search?q=harbour")
        show { SearchScreen() }
    }

    @Test
    fun titlesThatAreMissingLeadToTheirPage() =
        runTest {
            val result = WantedLookupResult("wire:movie:77", MediaKind.MOVIE, "Harbour of Salt", year = 2024)
            server.bodies[LOOKUP] = json.encodeToString(WantedLookupResponse(listOf(result)))
            openSearch(setOf(Permission.ManageTorrents))
            waitUntil { "Harbour of Salt" in text() }
            assertContains(text(), "Not in your library")
            assertContains(text(), "Movie · 2024")
            root.all("a.as-poster-link").single().click()
            assertEquals(listOf(newTitleAddress("wire:movie:77")), router.opened)
        }

    @Test
    fun aBrokenMetadataProviderIsTold() =
        runTest {
            server.failures["GET $LOOKUP"] = json.encodeToString(AcquisitionError(AcquisitionProblem.PROVIDER_UNREACHABLE))
            openSearch(setOf(Permission.ManageTorrents))
            waitUntil { "Not in your library" in text() && buttons("Try again").isNotEmpty() }
            assertContains(text(), "The metadata provider isn't responding")
        }

    @Test
    fun othersDoNotSeeWhatIsMissing() =
        runTest {
            server.bodies["/api/requests/search"] = "[]"
            openSearch(setOf(Permission.ViewCollection))
            waitUntil { "No results" in text() }
            settle()
            assertFalse("Not in your library" in text())
            assertTrue(server.requests.none { LOOKUP in it })
        }

    private fun answerPage(
        remoteId: String,
        page: MediaLookupResponse,
    ) {
        val path = "/api/requests/titles/$remoteId"
        server.bodies[path] = json.encodeToString(page)
        server.bodies[path.replace(":", "%3A")] = server.bodies.getValue(path)
    }

    private fun showNewTitle(remoteId: String) {
        val client = server.client
        val releases = RequestReleasesPresenter(client, ReleaseListPresenter(client))
        val presenter = NewTitleScreenPresenter(client, TitleStatusPresenter(client), releases)
        val props = NewTitleScreenProps(remoteId, hasOwnDownloads = true, onStored = { router.navigate(it.mediaId.value) })
        show { NewTitleScreen(remoteId, presenter.model(props)) }
    }

    @Test
    fun aTitleIsAddedToTheLibrary() =
        runTest {
            answer()
            answerPage("wire:movie:77", MovieResponse(movie("wire:movie:77")))
            server.results["/api/wanted"] = json.encodeToString(WantedTitleInfo(MetadataId("added")))
            server.bodies["/api/media/added"] = json.encodeToString<MediaLookupResponse>(MovieResponse(movie("added")))
            showNewTitle("wire:movie:77")
            waitUntil { buttons("Add to library").isNotEmpty() }
            button("Add to library").click()
            waitUntil { root.all("dialog select").isNotEmpty() }
            // There is only one library.
            assertEquals(1, root.all("dialog select").size)
            root.all("dialog button").single { it.textContent == "Add to library" }.click()
            waitUntil { router.opened.isNotEmpty() }
            assertEquals(listOf("added"), router.opened)
            assertEquals("wire:movie:77", json.decodeFromString<AddWantedBody>(server.changes.single()).remoteId)
        }

    @Test
    fun aShowIsAddedWithAllEpisodesAfterTellingHowManyThereAre() =
        runTest {
            answer()
            val shows = DownloadLibrary(LibraryId("shows"), "Shows", MediaKind.TV, isSetUp = true)
            server.bodies["/api/acquisitions/libraries"] = json.encodeToString(DownloadLibrariesResponse(listOf(shows)))
            val harbor = TvShow(MetadataId("wire:tv:5"), "Harbor", 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
            val seasons = listOf(1, 2).map { TvSeason(MetadataId("s$it"), "Season $it", "", it, airDate = null, tmdbId = null) }
            answerPage("wire:tv:5", TvShowResponse(harbor, seasons))
            server.results["/api/wanted/preview"] = json.encodeToString(MonitoringPreview(missingCount = 62))
            server.results["/api/wanted"] = json.encodeToString(WantedTitleInfo(MetadataId("added")))
            showNewTitle("wire:tv:5")
            waitUntil { buttons("Add to library").isNotEmpty() }
            button("Add to library").click()
            waitUntil { "62 episodes have aired" in text() }
            val choice = root.all("dialog label").first { "Also the missing ones" in it.textContent.orEmpty() }.querySelector("input")
            assertEquals(true, choice.asDynamic().checked)
            root.all("dialog button").single { it.textContent == "Add to library" }.click()
            waitUntil { root.all("dialog").isEmpty() }
            val body = json.decodeFromString<AddWantedBody>(server.changes.last())
            assertEquals(MonitoringRule.ALL, body.rule)
            assertEquals(true, body.includesMissing)
        }

    @Test
    fun aSearchByHandIsDownloadedWithoutATitle() =
        runTest {
            answer()
            server.results[SEARCHES] =
                search(release("one"), release("two"), b = SearchedProviderState.FAILED, problem = ProviderProblem.BLOCKED)
            show { DownloadsScreen(DownloadsTab.SEARCH) }
            waitUntil { root.all("form[role=search] input[type=search]").isNotEmpty() }
            enter(root.all("form[role=search] input[type=search]").single(), "varnholm")
            root.all("button").single { it.textContent == "Site b" }.click()
            settle(50)
            root.all("form[role=search] button[type=submit]").single().click()
            waitUntil { root.all(".as-release").size == 2 }
            val body = json.decodeFromString<SearchReleasesBody>(server.changes.first())
            assertEquals("varnholm", body.text)
            assertEquals(setOf(ReleaseProviderId("a")), body.providerIds)
            assertContains(text(), "Site b: The site refuses requests from this server")

            enter(root.all("[aria-label='Filter results']").single(), "two")
            waitUntil { root.all(".as-release").size == 1 }
            assertContains(text(), "1 of 2 results")
            server.results["$SEARCHES/s/download"] = json.encodeToString(acquisition("new"))
            button("Download Varnholm.2020.1080p-two").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            val confirm = root.all("dialog button").single { it.textContent == "Download" }
            confirm.focus()
            server.failures["POST $SEARCHES/s/download"] =
                json.encodeToString(AcquisitionError(AcquisitionProblem.RELEASE_NOT_LOADED, providerProblem = ProviderProblem.NOT_FOUND))
            confirm.click()
            waitUntil { "Try another release." in text() }
            settle(50)
            assertEquals<Any?>(confirm, document.activeElement)
            server.failures.clear()
            confirm.click()
            waitUntil { root.all("dialog").isEmpty() }
            settle(50)
            // The button for it is gone, but the row isn't.
            assertEquals<Any?>(root.all(".as-release-main").single(), document.activeElement)
            val download = json.decodeFromString<DownloadReleaseBody>(server.changes.last { "releaseId" in it })
            assertEquals("two", download.releaseId)
            assertNull(download.target)
        }

    private fun shownReleases() =
        root
            .all(".as-release-list")
            .firstOrNull()
            ?.all(".as-release")
            .orEmpty()
            .map { it.getAttribute("data-release") }

    @Test
    fun aBetterReleaseDoesNotGetUnderThePointer() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("b"), release("c"), b = SearchedProviderState.RUNNING)
            server.bodies["$SEARCHES/s"] = server.results.getValue(SEARCHES)
            openReleases()
            waitUntil { shownReleases().size == 2 }
            val list = root.all(".as-release-list").first()
            var isMoving = true
            val moving = MainScope().launch {
                while (isMoving) {
                    list.dispatchEvent(MouseEvent("mousemove", MouseEventInit(bubbles = true)))
                    delay(50)
                }
            }
            server.bodies["$SEARCHES/s"] = search(release("a"), release("b"), release("c"))
            waitUntil { shownReleases().size == 3 }
            assertEquals(listOf<String?>("b", "c", "a"), shownReleases())
            // It is still marked as the best one.
            assertEquals("a", root.all(".as-release.is-primary").single().getAttribute("data-release"))

            isMoving = false
            moving.join()
            waitUntil { shownReleases().firstOrNull() == "a" }
            assertEquals(listOf<String?>("a", "b", "c"), shownReleases())
        }

    @Test
    fun theFocusStaysOnItsRelease() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("b"), release("c"), b = SearchedProviderState.RUNNING)
            server.bodies["$SEARCHES/s"] = server.results.getValue(SEARCHES)
            openReleases()
            waitUntil { shownReleases().size == 2 }
            root.all(".as-release.is-primary .as-btn-primary").single().focus()
            server.bodies["$SEARCHES/s"] = search(release("a"), release("b"), release("c"))
            waitUntil { shownReleases().firstOrNull() == "a" }
            settle(50)
            assertEquals("Download Varnholm.2020.1080p-b", document.activeElement?.getAttribute("aria-label"))
        }

    @Test
    fun whatWasJustTypedIsSearched() =
        runTest {
            answer()
            server.results[SEARCHES] = search(release("one"))
            show { DownloadsScreen(DownloadsTab.SEARCH) }
            waitUntil { root.all("form[role=search] input[type=search]").isNotEmpty() }
            val field = root.all("form[role=search] input[type=search]").single()
            val button = root.all("form[role=search] button[type=submit]").single()
            button.click()
            settle(50)
            assertEquals<Any?>(field, document.activeElement)
            assertTrue(server.changes.isEmpty())

            // Without time to draw the page in between.
            field.asDynamic().value = "varnholm"
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            button.click()
            waitUntil { root.all(".as-release").size == 1 }
            assertEquals("varnholm", json.decodeFromString<SearchReleasesBody>(server.changes.first()).text)
        }

    @Test
    fun othersDoNotSeeTheDownloads() =
        runTest {
            answer(permissions = setOf(Permission.ViewCollection))
            show { DownloadsScreen(DownloadsTab.QUEUE) }
            waitUntil { "You can't see downloads" in text() }
            settle()
            assertTrue(server.requests.none { QUEUE in it || "releases" in it })
        }

    @Test
    fun theSearchIsOnlyATabWhenThereIsASite() =
        runTest {
            fun tabs() = root.all(".as-activity-tab").map { it.firstChild?.textContent }
            answer()
            show { DownloadsScreen(DownloadsTab.QUEUE) }
            waitUntil { tabs().size == 3 }
            assertEquals(listOf<String?>("Queue", "Search", "All downloads"), tabs())

            composition?.dispose()
            answer(sites = emptyList())
            show { DownloadsScreen(DownloadsTab.QUEUE) }
            waitUntil { tabs().size == 2 }
            settle()
            assertEquals(listOf<String?>("Queue", "All downloads"), tabs())
        }

    @Test
    fun withoutSitesTheSearchSaysWhatToDo() =
        runTest {
            answer(sites = emptyList())
            show { DownloadsScreen(DownloadsTab.SEARCH) }
            waitUntil { "No sites to search" in text() }
            assertContains(text(), "Ask a server administrator to add a site.")
            assertTrue(root.all("a").none { it.textContent == "Set up sites" })
        }

    @Test
    fun anotherReleaseIsChosenInsteadOfADownload() =
        runTest {
            answer(acquisitions = listOf(acquisition("a")))
            server.results[SEARCHES] = search(release("best"))
            show { DownloadsScreen(DownloadsTab.QUEUE) }
            waitUntil { buttons("More options for Varnholm").isNotEmpty() }
            settle()
            button("More options for Varnholm").click()
            choose("Try another release")
            waitUntil { buttons("Remove and choose").isNotEmpty() }
            // The last download is gone with it, so the queue is empty.
            server.beforeChange = { server.bodies[QUEUE] = server.bodies.getValue(QUEUE).replace(Regex("\"acquisitions\":\\[.*?\\],"), "") }
            button("Remove and choose").click()
            waitUntil { root.all(".as-release.is-primary").isNotEmpty() }
            assertContains(server.requests, "DELETE $QUEUE/a")
            assertContains(text(), "Releases for Varnholm")
        }

    @Test
    fun theServerSaysWhyItChoseTheNextRelease() =
        runTest {
            val failure = AcquisitionEvent(
                id = 1,
                happenedAt = Clock.System.now(),
                kind = AcquisitionEventKind.FAILED,
                acquisitionId = AcquisitionId("before"),
                metadataId = movie.id,
                title = movie.title,
                reason = AcquisitionReason.INCOMPLETE,
            )
            val next = AcquisitionInfo(
                id = AcquisitionId("next"),
                protocol = DownloadProtocol.TORRENT,
                metadataId = movie.id,
                title = movie.title,
                state = AcquisitionState.DOWNLOADING,
                releaseTitle = "Varnholm.2020-next",
                previousId = AcquisitionId("before"),
                createdAt = epoch,
            )
            answer(acquisitions = listOf(next), events = listOf(failure))
            show { DownloadsScreen(DownloadsTab.QUEUE) }
            waitUntil { "Instead of a release that failed: Parts" in text() }
            assertContains(text(), "Instead of a release that failed: Parts of the download are missing")
        }

    /** Like [release], judged by a policy. */
    private fun scored(
        id: String,
        percent: Int,
        refused: String? = null,
    ) = release(id, *listOfNotNull(RefusalReason.TOO_SMALL.takeIf { refused != null }).toTypedArray()).let {
        FoundRelease(
            id = it.id,
            title = it.title,
            protocol = it.protocol,
            locations = it.locations,
            sizeBytes = it.sizeBytes,
            quality = it.quality,
            refusals = it.refusals,
            canDownload = true,
            labels = listOf("1080p WEB", "HEVC", "4.0 GB"),
            score = ReleaseScore(
                percent = percent,
                parts = listOf(
                    ReleaseScorePart("picture", "Picture quality", 10.0, 10, "1080p WEB"),
                    ReleaseScorePart("codec", "Video codec", percent / 50.0, 3, "HEVC"),
                ),
                refused = refused,
            ),
        )
    }

    @Test
    fun aPolicyTellsWhyAReleaseIsTheBest() =
        runTest {
            answer()
            val found = json.decodeFromString<ReleaseSearchInfo>(search())
            server.results[SEARCHES] = json.encodeToString(
                ReleaseSearchInfo(
                    id = found.id,
                    target = found.target,
                    isRunning = false,
                    startedAt = found.startedAt,
                    expiresAt = found.expiresAt,
                    providers = found.providers,
                    releases = listOf(scored("FOX", 88), scored("LYNX", 70), scored("OWL", 90, refused = "4K")),
                    policyName = "Movies",
                ),
            )
            openReleases()
            waitUntil { root.all(".as-release").size == 3 }
            assertContains(text(), "Policy: Movies")
            val rows = root.all(".as-release")
            assertContains(rows[0].textContent.orEmpty(), "88% · Best match")
            assertFalse("Best match" in rows[1].textContent.orEmpty())
            assertEquals(1, root.all(".as-release-why").size)
            assertEquals(2, rows[0].querySelectorAll(".as-score li").length)
            rows.forEach { assertContains(it.textContent.orEmpty(), "Site a") }
            // What is refused is there at once, with the reason.
            assertContains(text(), "Not suitable (1)")
            assertTrue(rows[2].all(".as-btn-primary").isEmpty())

            // It doesn't start before all reasons were seen.
            rows[2].all("button").last().click()
            waitUntil { root.all("dialog").size == 2 }
            assertEquals(2, root.all("dialog").size)
            assertTrue(server.requests.none { it.endsWith("/download") })
        }

    @Test
    fun blockedReleasesThatDidNotLoadCanBeLoadedAgain() =
        runTest {
            answer()
            show { DownloadsScreen(DownloadsTab.HISTORY) }
            waitUntil { "Couldn't load the blocked releases." in text() }
            assertContains(text(), "Couldn't load the blocked releases.")
            val blocked = BlockedRelease(
                id = 7,
                releaseTitle = "Varnholm.2020-bad",
                protocol = DownloadProtocol.TORRENT,
                metadataId = movie.id,
                title = movie.title,
                reason = AcquisitionReason.INCOMPLETE,
                blockedAt = epoch,
            )
            server.bodies["/api/blocked-releases"] = json.encodeToString(BlockedReleasesResponse(listOf(blocked)))
            root
                .all("[role=alert]")
                .single { "blocked releases" in it.textContent.orEmpty() }
                .all("button")
                .single()
                .click()
            waitUntil { buttons("Show blocked releases").isNotEmpty() }
            assertEquals(1, buttons("Show blocked releases").size)
            assertFalse("Couldn't load the blocked releases." in text())
        }

    @Test
    fun aBlockedReleaseIsAllowedAgain() =
        runTest {
            answer()
            val blocked = BlockedRelease(
                id = 7,
                releaseTitle = "Varnholm.2020-bad",
                protocol = DownloadProtocol.TORRENT,
                metadataId = movie.id,
                title = movie.title,
                reason = AcquisitionReason.INCOMPLETE,
                blockedAt = epoch,
            )
            server.bodies["/api/blocked-releases"] = json.encodeToString(BlockedReleasesResponse(listOf(blocked)))
            show { DownloadsScreen(DownloadsTab.HISTORY) }
            waitUntil { buttons("Show blocked releases").isNotEmpty() }
            button("Show blocked releases").click()
            waitUntil { buttons("Allow Varnholm.2020-bad").isNotEmpty() }
            button("Allow Varnholm.2020-bad").click()
            waitUntil { "No releases are blocked." in text() }
            assertContains(server.requests, "DELETE /api/blocked-releases/7")
        }
}
