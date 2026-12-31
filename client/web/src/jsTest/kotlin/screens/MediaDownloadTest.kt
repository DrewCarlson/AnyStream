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
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.OtherReleaseState
import anystream.models.Permission
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.TvShow
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionHistoryResponse
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AddAcquisitionBody
import anystream.models.api.ClientStatus
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.FoundRelease
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.PresentFileInfo
import anystream.models.api.PresentFilesResponse
import anystream.models.api.ReleaseLocation
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.presentation.policies.FakePolicies
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val QUEUE = "/api/acquisitions"

class MediaDownloadTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val epoch = Instant.fromEpochSeconds(0)
    private val movie = Movie(
        id = MetadataId("movie"),
        title = "Varnholm",
        overview = "",
        tmdbId = 1,
        imdbId = null,
        runtime = 100.minutes,
        releaseDate = null,
        createdAt = epoch,
        contentRating = null,
    )
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private suspend fun open(
        acquisition: TitleAcquisition? = null,
        permission: Permission = Permission.ViewCollection,
        libraryKind: MediaKind = MediaKind.MOVIE,
    ) {
        val client = ClientStatus(
            id = DownloadClientId("home"),
            name = "Home",
            type = DownloadClientType.QBITTORRENT,
            protocol = DownloadProtocol.TORRENT,
            isWorking = true,
        )
        val library = DownloadLibrary(LibraryId("library"), "Library", libraryKind, isSetUp = true)
        server.bodies[QUEUE] = json.encodeToString(AcquisitionsResponse(clients = listOf(client)))
        server.bodies["$QUEUE/libraries"] = json.encodeToString(DownloadLibrariesResponse(listOf(library)))
        server.bodies["$QUEUE/history"] = json.encodeToString(AcquisitionHistoryResponse())
        server.bodies["/api/media/movie"] =
            json.encodeToString<MediaLookupResponse>(MovieResponse(movie, acquisition = acquisition))
        server.session.writePermissions(setOf(permission))
        val presenter = MediaScreenPresenter(server.client)
        val props = MediaScreenProps(movie.id, WatchedChanges(server.client, MainScope()))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) } }
        waitUntil { root.querySelector(".as-media-availability, .as-title-progress") != null }
        settle()
    }

    /** Of a show whose episodes have files in the second library. */
    private suspend fun openShow() {
        val client = ClientStatus(DownloadClientId("home"), "Home", DownloadClientType.QBITTORRENT, null, isWorking = true)
        val libraries = listOf("anime", "shows").map { DownloadLibrary(LibraryId(it), it, MediaKind.TV, isSetUp = true) }
        val show = TvShow(MetadataId("show"), "The Harbour", tmdbId = 1, overview = "", firstAirDate = null, createdAt = epoch)
        server.bodies[QUEUE] = json.encodeToString(AcquisitionsResponse(clients = listOf(client)))
        server.bodies["$QUEUE/libraries"] = json.encodeToString(DownloadLibrariesResponse(libraries))
        server.bodies["$QUEUE/history"] = json.encodeToString(AcquisitionHistoryResponse())
        server.bodies["/api/media/show"] =
            json.encodeToString<MediaLookupResponse>(TvShowResponse(show, seasons = emptyList(), libraryId = LibraryId("shows")))
        server.session.writePermissions(setOf(Permission.ManageTorrents))
        val presenter = MediaScreenPresenter(server.client)
        val props = MediaScreenProps(show.id, WatchedChanges(server.client, MainScope()))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) } }
        waitUntil { "The Harbour" in text() }
        settle()
        root.all("button").first { it.textContent?.trim() == "Add download" }.click()
        waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
        settle()
    }

    private suspend fun addLink() {
        val field = root.all("dialog input[type=text]").first()
        field.asDynamic().value = "magnet:?xt=urn:btih:abc"
        field.dispatchEvent(Event("input", EventInit(bubbles = true)))
        settle(50)
        root.all("dialog button").single { it.textContent == "Add" }.click()
    }

    private fun answerSuggestion() {
        val path = "/api/wanted/suggestions/s"
        val suggestion = WantedSuggestion(ReleaseSearchId("s"), "Varnholm.2020.1080p-FOX", quality = "1080p WEB-DL", foundAt = epoch)
        val status = WantedStatus(WantedState.SUGGESTED, suggestion = suggestion)
        val version = WantedVersion(WantedVersionId("v"), LibraryId("library"), isMonitored = true, status = status)
        server.bodies["/api/wanted/movie"] = json.encodeToString(WantedTitleInfo(movie.id, versions = listOf(version)))
        server.bodies[path] = json.encodeToString(
            FoundRelease(
                id = "x",
                title = suggestion.releaseTitle,
                protocol = DownloadProtocol.TORRENT,
                locations = listOf(ReleaseLocation(ReleaseProviderId("a"), "Site a")),
                quality = suggestion.quality,
                score = FakePolicies.fox.score,
                canDownload = true,
            ),
        )
        server.results[path] = ""
    }

    @Test
    fun aSuggestedReleaseOpensItsDetails() =
        runTest {
            answerSuggestion()
            open(permission = Permission.ManageTorrents)
            waitUntil { root.querySelector(".as-wanted-release") != null }
            assertContains(text(), "Varnholm.2020.1080p-FOX")
            (root.querySelector(".as-wanted-release") as HTMLElement).click()
            waitUntil { root.querySelector("dialog .as-score") != null }
            assertContains(root.querySelector("dialog")?.textContent.orEmpty(), "Fits the policy: 87")
            root.all("dialog button").single { it.textContent == "Download" }.click()
            waitUntil { "POST /api/wanted/suggestions/s" in server.requests }
            assertContains(server.requests, "POST /api/wanted/suggestions/s")
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun othersDontSeeASuggestedRelease() =
        runTest {
            answerSuggestion()
            open()
            assertNull(root.querySelector(".as-wanted-release"))
            assertFalse("GET /api/wanted/movie" in server.requests)
        }

    @Test
    fun theServerFindsTheLibraryOfAShowWithFiles() =
        runTest {
            openShow()
            assertTrue(root.all("dialog select").isEmpty())
            addLink()
            waitUntil { "POST $QUEUE" in server.requests }
            val body = json.decodeFromString<AddAcquisitionBody>(server.changes.last { "\"target\"" in it && "\"replacedFiles\"" in it })
            assertNull(body.target.libraryId)
            // As it's set for the client.
            assertNull(body.seeds)
        }

    @Test
    fun presentFilesAreNamedAndOnlyReplacedWhenThePersonWantsIt() =
        runTest {
            val files = listOf(
                PresentFileInfo(MediaLinkId("a"), "my recording.mkv", isOwn = true, sizeBytes = 5, modifiedAt = 7),
                PresentFileInfo(MediaLinkId("b"), "Episode 2.mkv", sizeBytes = 6, modifiedAt = 8),
            )
            server.results["$QUEUE/present-files"] = json.encodeToString(PresentFilesResponse(files))
            openShow()
            waitUntil { "my recording.mkv" in text() }
            assertContains(text(), "Episode 2.mkv")
            val choice = root.all("dialog select").single() as HTMLSelectElement
            // One of them isn't from the server.
            assertEquals(0, choice.selectedIndex)
            addLink()
            waitUntil { "POST $QUEUE" in server.requests }
            json.decodeFromString<AddAcquisitionBody>(server.changes.last { "\"link\"" in it }).run {
                assertTrue(target.keepsOthers)
                assertTrue(replacedFiles.isEmpty())
            }

            composition?.dispose()
            openShow()
            waitUntil { "my recording.mkv" in text() }
            val second = root.all("dialog select").single() as HTMLSelectElement
            second.selectedIndex = 1
            second.dispatchEvent(Event("change", EventInit(bubbles = true)))
            settle(50)
            addLink()
            waitUntil { server.requests.count { it == "POST $QUEUE" } == 2 }
            json.decodeFromString<AddAcquisitionBody>(server.changes.last { "\"link\"" in it }).run {
                assertFalse(target.keepsOthers)
                assertEquals(files, replacedFiles)
            }
        }

    @Test
    fun filesOfTheServerAreReplacedByDefault() =
        runTest {
            val file = PresentFileInfo(MediaLinkId("b"), "Episode 2.mkv", sizeBytes = 6, modifiedAt = 8)
            server.results["$QUEUE/present-files"] = json.encodeToString(PresentFilesResponse(listOf(file)))
            openShow()
            waitUntil { "Episode 2.mkv" in text() }
            assertEquals(1, (root.all("dialog select").single() as HTMLSelectElement).selectedIndex)
        }

    @Test
    fun aSingleTorrentIsNotSeeded() =
        runTest {
            openShow()
            assertFalse("More options" in text())
            val field = root.all("dialog input[type=text]").first()

            suspend fun enter(link: String) {
                field.asDynamic().value = link
                field.dispatchEvent(Event("input", EventInit(bubbles = true)))
                settle(50)
            }
            enter("https://site.test/file.nzb?key=1")
            assertFalse("More options" in text())
            enter("magnet:?xt=urn:btih:abc")
            root.all("dialog button").single { it.textContent == "More options" }.click()
            waitUntil { "After the download" in text() }
            val choice = root.all("dialog select").single() as HTMLSelectElement
            assertEquals(0, choice.selectedIndex)
            choice.asDynamic().value = "2"
            choice.dispatchEvent(Event("change", EventInit(bubbles = true)))
            settle(50)
            assertContains(text(), "private trackers still seed")
            root.all("dialog button").single { it.textContent == "Add" }.click()
            waitUntil { "POST $QUEUE" in server.requests }
            assertEquals(
                false,
                json
                    .decodeFromString<AddAcquisitionBody>(
                        server.changes.last {
                            "\"target\"" in it &&
                                "\"replacedFiles\"" in it
                        },
                    ).seeds,
            )
        }

    @Test
    fun theLibraryWithTheFilesComesFirstWhenTheServerAsks() =
        runTest {
            server.failures["POST $QUEUE"] = json.encodeToString(AcquisitionError(AcquisitionProblem.LIBRARY_REQUIRED))
            openShow()
            addLink()
            waitUntil { root.all("dialog select").isNotEmpty() }
            assertEquals(1, (root.all("dialog select").single() as HTMLSelectElement).selectedIndex)
        }

    @Test
    fun theVersionsOfATitleAreAChoiceOnItsPageToo() =
        runTest {
            val versions = listOf("HD", "4K").map { WantedVersion(WantedVersionId(it), LibraryId("shows"), label = it) }
            server.bodies["/api/wanted/show"] = json.encodeToString(WantedTitleInfo(MetadataId("show"), versions = versions))
            openShow()
            waitUntil { root.all("dialog select").isNotEmpty() }
            assertContains(text(), "4K")
        }

    private fun text() = root.textContent.orEmpty()

    @Test
    fun viewersSeeHowFarItIs() =
        runTest {
            open(TitleAcquisition(AcquisitionState.DOWNLOADING, progress = 0.45f, secondsLeft = 720))
            assertEquals(
                listOf<String?>("Downloading", "45%"),
                root.all(".as-title-progress-head span").mapNotNull {
                    it.textContent?.ifEmpty { null }
                },
            )
            assertEquals("12 min left", root.querySelector(".as-title-progress p")?.textContent)
            assertEquals(1, root.all(".as-title-progress-bar").size)
            assertEquals(listOf<String?>("Play when ready"), root.all(".as-media-play").map { it.textContent })
            assertFalse("Not in your library" in text())
            assertTrue(root.all(".as-title-progress a").isEmpty())
            // They can't do anything about it, so nothing is asked for them.
            assertTrue(server.requests.none { QUEUE in it })
            assertFalse("Add download" in text())
        }

    @Test
    fun managersGetToTheirDownloads() =
        runTest {
            open(TitleAcquisition(AcquisitionState.NEEDS_ATTENTION, acquisitionId = AcquisitionId("a")), Permission.ManageTorrents)
            assertEquals("/downloads", root.all(".as-title-progress a").single().getAttribute("href"))
            assertFalse(root.all(".as-media-play").any { it.textContent == "Add download" })
        }

    @Test
    fun aFailedDownloadIsNotShownAsOneThatLoads() =
        runTest {
            val state = AcquisitionState.FAILED
            open(TitleAcquisition(state, progress = 0.4f, otherRelease = OtherReleaseState.SEARCHING), Permission.ManageTorrents)
            assertContains(text(), "Looking for another release")
            assertFalse("%" in text())
            // The next one can be waited for.
            assertEquals(listOf<String?>("Play when ready"), root.all(".as-media-play").map { it.textContent })
        }

    @Test
    fun aTorrentThatOnlyStaysForItsSiteIsNotShownAsOneThatLoads() =
        runTest {
            val stalled = TitleAcquisition(
                state = AcquisitionState.DOWNLOADING,
                progress = 0.4f,
                acquisitionId = AcquisitionId("a"),
                isSuperseded = true,
            )
            open(stalled, Permission.ManageTorrents)
            assertContains(text(), "No sources")
            assertFalse("Downloading" in text())
            assertTrue(root.all(".as-title-progress-bar").isEmpty())
            assertEquals(listOf<String?>("Add download"), root.all(".as-media-play").map { it.textContent })
        }

    @Test
    fun anotherReleaseIsChosenWhenTheServerFindsNone() =
        runTest {
            val failed = TitleAcquisition(
                state = AcquisitionState.FAILED,
                acquisitionId = AcquisitionId("a"),
                otherRelease = OtherReleaseState.NOT_FOUND,
            )
            open(failed, Permission.ManageTorrents)
            assertContains(text(), "No other release found")
            // Without sites a link can still be added.
            assertEquals(listOf<String?>("Add download"), root.all(".as-media-play").map { it.textContent })
        }

    @Test
    fun aTitleWithoutFilesIsDownloadedFromItsPage() =
        runTest {
            open(permission = Permission.ManageTorrents)
            assertContains(text(), "Not in your library")
            root.all(".as-media-play").single { it.textContent == "Add download" }.click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            // The title is known already.
            val field = root.all("dialog input[type=text]").single()
            field.asDynamic().value = "magnet:?xt=urn:btih:abc"
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            server.results[QUEUE] = json.encodeToString(
                AcquisitionInfo(
                    id = AcquisitionId("a"),
                    protocol = DownloadProtocol.TORRENT,
                    state = AcquisitionState.SENDING,
                    releaseTitle = "Varnholm",
                    createdAt = epoch,
                ),
            )
            waitUntil { !root.all("dialog button").single { it.textContent == "Add" }.hasAttribute("disabled") }
            root.all("dialog button").single { it.textContent == "Add" }.click()
            waitUntil { "POST $QUEUE" in server.requests }
            assertEquals(
                movie.id,
                json
                    .decodeFromString<AddAcquisitionBody>(
                        server.changes.last {
                            "\"target\"" in it &&
                                "\"replacedFiles\"" in it
                        },
                    ).target.metadataId,
            )
        }

    @Test
    fun aSuggestionIsDownloadedWithTheMainButton() =
        runTest {
            val suggestion = WantedSuggestion(ReleaseSearchId("s"), "Varnholm.2020.1080p", quality = "1080p WEB-DL", foundAt = epoch)
            val status = WantedStatus(WantedState.SUGGESTED, suggestion = suggestion)
            val version = WantedVersion(WantedVersionId("v"), LibraryId("library"), isMonitored = true, status = status)
            server.bodies["/api/wanted/movie"] = json.encodeToString(WantedTitleInfo(movie.id, versions = listOf(version)))
            open(permission = Permission.ManageTorrents)
            waitUntil { root.all(".as-media-play").any { it.textContent == "Download" } }
            assertEquals(1, root.all("button").count { it.textContent?.trim() == "Download" })
            assertEquals(1, root.all("button").count { it.textContent?.trim() == "Not this release" })
        }

    @Test
    fun nothingIsOfferedWithoutALibraryForIt() =
        runTest {
            open(permission = Permission.ManageTorrents, libraryKind = MediaKind.TV)
            assertTrue(root.all(".as-media-play").isEmpty())
        }
}
