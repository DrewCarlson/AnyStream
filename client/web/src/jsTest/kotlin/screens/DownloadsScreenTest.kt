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
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.ReleaseProviderId
import anystream.models.api.AcquisitionHistoryResponse
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.ClientDownloadFile
import anystream.models.api.ClientDownloadFilesResponse
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.ClientStatus
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientSettings
import anystream.models.api.DownloadClientsResponse
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProvidersResponse
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.events.Event
import org.w3c.files.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val DOWNLOADS = "/api/client-downloads"

class DownloadsScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show() {
        composition = renderComposable(root) { FakeApp(server.client, router) { DownloadsScreen(DownloadsTab.ALL) } }
    }

    private fun client(
        type: DownloadClientType,
        name: String = type.name,
        problem: ClientDownloadsProblem? = null,
        canPause: Boolean = true,
    ) = ClientStatus(
        id = DownloadClientId(type.name),
        name = name,
        type = type,
        protocol = type.protocol,
        isWorking = problem == null,
        problem = problem,
        canPause = canPause,
    )

    private fun download(
        name: String,
        state: ClientDownloadState,
        type: DownloadClientType = DownloadClientType.QBITTORRENT,
        message: String? = null,
        isOwn: Boolean = true,
        bytesPerSecond: Long = 0,
    ) = ClientDownloadInfo(
        clientId = DownloadClientId(type.name),
        id = name.lowercase(),
        name = name,
        protocol = type.protocol,
        state = state,
        sizeBytes = 10_000_000,
        leftBytes = if (state.isComplete) 0 else 5_000_000,
        message = message,
        isOwn = isOwn,
        bytesPerSecond = bytesPerSecond,
    )

    private fun answer(
        clients: List<ClientStatus>,
        vararg downloads: ClientDownloadInfo,
    ) {
        server.bodies[DOWNLOADS] = json.encodeToString(ClientDownloadsResponse(clients, downloads.toList()))
        server.bodies["/api/acquisitions"] = json.encodeToString(AcquisitionsResponse(clients = clients))
        server.bodies["/api/acquisitions/history"] = json.encodeToString(AcquisitionHistoryResponse())
    }

    private fun text() = root.textContent.orEmpty()

    private fun buttons(name: String) =
        root.all("button").filter { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private fun button(name: String) = buttons(name).single()

    private suspend fun choose(entry: String) {
        button("More options for Movie").click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent?.trim() == entry }.click()
        waitUntil { root.all("dialog").isNotEmpty() }
    }

    @Test
    fun aFailureCanBeTriedAgain() =
        runTest {
            show()
            waitUntil { "Couldn't load your downloads" in text() }
            assertContains(text(), "Couldn't load your downloads")

            answer(listOf(client(DownloadClientType.QBITTORRENT)))
            button("Try again").click()
            waitUntil { "No downloads" in text() }
            assertContains(text(), "No downloads")
        }

    @Test
    fun whatIsMissingIsShownToThoseWhoCanDoIt() =
        runTest {
            answer(emptyList())
            server.bodies["/api/download-clients"] = json.encodeToString(DownloadClientsResponse())
            server.bodies["/api/release-providers"] = json.encodeToString(ReleaseProvidersResponse(listOf(site(isEnabled = false))))
            server.session.writePermissions(setOf(Permission.ManageTorrents, Permission.ConfigureSystem))
            showQueue()
            waitUntil { steps().size == 3 }
            assertEquals(3, steps().size)
            assertTrue(steps().none { it.classList.contains("is-done") })
            settle()
            assertFalse("Nothing is downloading" in text())
            steps()[1].click()
            assertEquals(listOf("/settings/downloads#downloads.sites"), router.opened)
        }

    @Test
    fun finishedStepsHaveACheckMark() =
        runTest {
            answer(listOf(client(DownloadClientType.QBITTORRENT)))
            val settings = DownloadClientSettings(DownloadClientType.QBITTORRENT, "Home", url = "http://client.test")
            server.bodies["/api/download-clients"] =
                json.encodeToString(DownloadClientsResponse(listOf(DownloadClientInfo(DownloadClientId("home"), settings))))
            server.bodies["/api/release-providers"] = json.encodeToString(ReleaseProvidersResponse(listOf(site(isEnabled = true))))
            server.bodies["/api/acquisitions/libraries"] = libraries(isSetUp = false)
            server.session.writePermissions(setOf(Permission.ManageTorrents, Permission.ConfigureSystem))
            showQueue()
            waitUntil { steps().size == 3 }
            assertEquals(listOf(true, true, false), steps().map { it.classList.contains("is-done") })

            composition?.dispose()
            server.bodies["/api/acquisitions/libraries"] = libraries(isSetUp = true)
            showQueue()
            waitUntil { "Nothing is downloading" in text() }
            settle()
            assertFalse("Set up downloads" in text())
        }

    private fun steps() = root.all(".as-download-setup a")

    private fun showQueue() {
        composition = renderComposable(root) { FakeApp(server.client, router) { DownloadsScreen(DownloadsTab.QUEUE) } }
    }

    private fun site(isEnabled: Boolean) =
        ReleaseProviderInfo(ReleaseProviderId("a"), "A", protocol = null, settings = ReleaseProviderSettings(isEnabled))

    private fun libraries(isSetUp: Boolean) =
        json.encodeToString(DownloadLibrariesResponse(listOf(DownloadLibrary(LibraryId("movies"), "Movies", MediaKind.MOVIE, isSetUp))))

    @Test
    fun othersAreSentToAnAdministrator() =
        runTest {
            answer(emptyList())
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            show()
            waitUntil { "Downloads aren't set up yet" in text() }
            assertContains(text(), "Ask a server administrator")
            assertEquals(0, root.all(".as-empty-state ol, .as-empty-state a").size)
        }

    @Test
    fun theReasonIsShownInsteadOfAnEmptyList() =
        runTest {
            answer(listOf(client(DownloadClientType.QBITTORRENT, "Home", ClientDownloadsProblem.LOGIN_REFUSED)))
            show()
            waitUntil { "rejected the login" in text() }
            assertContains(text(), "Home rejected the login")
            assertFalse("No downloads" in text())
            assertFalse("Download settings" in text())
        }

    @Test
    fun aBrokenClientLeadsToItsSettings() =
        runTest {
            answer(listOf(client(DownloadClientType.QBITTORRENT, "Home", ClientDownloadsProblem.LOGIN_REFUSED)))
            server.session.writePermissions(setOf(Permission.ManageTorrents, Permission.ConfigureSystem))
            composition = renderComposable(root) { FakeApp(server.client, router) { DownloadsScreen(DownloadsTab.QUEUE) } }
            waitUntil { "rejected the login" in text() }
            // Nobody knows whether something is downloading.
            assertFalse("Nothing is downloading" in text())
            waitUntil { "All downloads" in text() }
            assertContains(text(), "All downloads")
            root.all("a").single { it.textContent == "Download settings" }.click()
            assertEquals(listOf("/settings/downloads"), router.opened)
        }

    @Test
    fun aClientThatWorksIsShownNextToOneThatDoesNot() =
        runTest {
            answer(
                listOf(
                    client(DownloadClientType.QBITTORRENT, "Torrents", ClientDownloadsProblem.UNREACHABLE),
                    client(DownloadClientType.SABNZBD, "Usenet"),
                ),
                download("Movie", ClientDownloadState.EXTRACTING, DownloadClientType.SABNZBD),
            )
            show()
            waitUntil { "Movie" in text() }
            assertContains(
                root
                    .all("[role=alert]")
                    .single()
                    .textContent
                    .orEmpty(),
                "Couldn't connect to Torrents.",
            )
            assertContains(text(), "Extracting · 50% · 10 MB · Usenet")
        }

    @Test
    fun problemsComeFirstWithTheirMessage() =
        runTest {
            answer(
                listOf(client(DownloadClientType.QBITTORRENT)),
                download("Done", ClientDownloadState.FINISHED),
                download("Broken", ClientDownloadState.FAILED, message = "Disk full"),
                download("Active", ClientDownloadState.DOWNLOADING),
            )
            show()
            waitUntil { "Broken" in text() }
            assertEquals(listOf("Needs attention", "Downloading", "Finished"), root.all("h3").map { it.textContent })
            assertEquals(listOf("Broken", "Active", "Done"), root.all(".as-setting-label").map { it.textContent })
            assertContains(text(), "Disk full")
            assertEquals(1, root.all(".as-download-progress").size)
        }

    @Test
    fun onlyTheNewestFinishedDownloadsAreShownAtFirst() =
        runTest {
            val downloads = List(60) { download("Movie $it", ClientDownloadState.FINISHED) }
            answer(listOf(client(DownloadClientType.QBITTORRENT)), *downloads.toTypedArray())
            show()
            waitUntil { "Movie 1" in text() }
            assertEquals(50, root.all(".as-download").size)
            button("Show all 60").click()
            waitUntil { root.all(".as-download").size == 60 }
            assertEquals(60, root.all(".as-download").size)
        }

    @Test
    fun whatWasAddedElsewhereIsApartAndDoesNotCount() =
        runTest {
            answer(
                listOf(client(DownloadClientType.QBITTORRENT)),
                download("Foreign", ClientDownloadState.DOWNLOADING, isOwn = false, bytesPerSecond = 5_000_000),
                download("Movie", ClientDownloadState.DOWNLOADING, bytesPerSecond = 1_000_000),
            )
            show()
            waitUntil { "Movie" in text() }
            assertContains(text(), "Downloading at 1 MB/s")
            assertEquals(listOf("Movie"), root.all(".as-setting-label").map { it.textContent })
            button("Other downloads (1)").click()
            waitUntil { root.all(".as-setting-label").size == 2 }
            assertEquals(listOf("Movie", "Foreign"), root.all(".as-setting-label").map { it.textContent })
            assertEquals(1, buttons("Pause Foreign").size)
            assertEquals(1, buttons("More options for Foreign").size)
        }

    @Test
    fun onlyDownloadsFromElsewhereAreNotCalledDownloading() =
        runTest {
            answer(
                listOf(client(DownloadClientType.QBITTORRENT)),
                download("Foreign", ClientDownloadState.DOWNLOADING, isOwn = false, bytesPerSecond = 5_000_000),
            )
            show()
            waitUntil { "Other downloads (1)" in text() }
            assertContains(text(), "Nothing is downloading")
            assertFalse("Foreign" in text())
        }

    @Test
    fun aClientThatCannotPauseHasNoButtonForIt() =
        runTest {
            answer(
                listOf(client(DownloadClientType.QBITTORRENT, canPause = false)),
                download("Movie", ClientDownloadState.DOWNLOADING),
            )
            show()
            waitUntil { "Movie" in text() }
            assertEquals(0, buttons("Pause Movie").size)
        }

    @Test
    fun aMagnetLinkIsAdded() =
        runTest {
            answer(listOf(client(DownloadClientType.QBITTORRENT)))
            server.results[DOWNLOADS] = """{"clientId":"QBITTORRENT","id":"abc"}"""
            show()
            waitUntil { "No downloads" in text() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            assertTrue(button("Add").hasAttribute("disabled"))
            val field = root.all("dialog input[type=text]").first()
            field.asDynamic().value = " magnet:?xt=urn:btih:abc "
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            waitUntil { !button("Add").hasAttribute("disabled") }
            button("Add").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertContains(server.requests, "POST $DOWNLOADS")
            val sent = json.decodeFromString<AddClientDownloadBody>(server.changes.single())
            assertEquals("magnet:?xt=urn:btih:abc", sent.link)
            assertEquals(null, sent.file)
        }

    @Test
    fun aFileIsAddedWithItsContent() =
        runTest {
            answer(listOf(client(DownloadClientType.SABNZBD)))
            server.results[DOWNLOADS] = """{"clientId":"SABNZBD","id":"abc"}"""
            show()
            waitUntil { "No downloads" in text() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=file]").isNotEmpty() }
            val input = root.all("dialog input[type=file]").single()
            val transfer = js("new DataTransfer()")
            transfer.items.add(File(arrayOf("<nzb>"), "Movie.nzb"))
            input.asDynamic().files = transfer.files
            input.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { "Movie.nzb" in text() }
            val password = root.all("dialog label").single { it.textContent.orEmpty().startsWith("Password") }.querySelector("input")!!
            password.asDynamic().value = "words "
            password.dispatchEvent(Event("input", EventInit(bubbles = true)))
            settle(50)
            button("Add").click()
            waitUntil { root.all("dialog").isEmpty() }
            val sent = json.decodeFromString<AddClientDownloadBody>(server.changes.single())
            assertEquals("Movie.nzb", sent.fileName)
            assertEquals("PG56Yj4=", sent.file)
            assertEquals("words", sent.password)
            assertEquals(null, sent.link)
        }

    @Test
    fun aFileThatIsTooLargeIsNotSent() =
        runTest {
            answer(listOf(client(DownloadClientType.SABNZBD)))
            show()
            waitUntil { "No downloads" in text() }
            button("Add download").click()
            waitUntil { root.all("dialog input[type=file]").isNotEmpty() }
            val input = root.all("dialog input[type=file]").single()
            val transfer = js("new DataTransfer()")
            transfer.items.add(File(arrayOf("a".repeat(MAX_DOWNLOAD_FILE_BYTES + 1)), "Show.nzb"))
            input.asDynamic().files = transfer.files
            input.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { "too large" in text() }
            assertContains(text(), "This file is too large. Choose one up to 32 MB.")
            assertTrue(button("Add").hasAttribute("disabled"))
            assertTrue(server.changes.isEmpty())
        }

    @Test
    fun othersAreNotSentToTheSettings() =
        runTest {
            answer(listOf(client(DownloadClientType.QBITTORRENT, "Home", ClientDownloadsProblem.LOGIN_REFUSED)))
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            show()
            waitUntil { "rejected the login" in text() }
            assertContains(text(), "Ask a server administrator to correct the login.")
            assertFalse("settings" in text())
        }

    @Test
    fun downloadsThatDoNotTransferAreNotCalledNothing() =
        runTest {
            answer(
                listOf(client(DownloadClientType.SABNZBD)),
                download("Movie", ClientDownloadState.EXTRACTING, DownloadClientType.SABNZBD),
            )
            show()
            waitUntil { "Movie" in text() }
            assertFalse("Nothing is downloading" in text())
        }

    @Test
    fun aClientThatIsAddedElsewhereAppears() =
        runTest {
            answer(emptyList())
            show()
            waitUntil { "Downloads aren't set up yet" in text() }
            answer(listOf(client(DownloadClientType.QBITTORRENT)))
            // It takes a few seconds until the page asks again.
            repeat(4) { waitUntil { "No downloads" in text() } }
            assertContains(text(), "No downloads")
        }

    @Test
    fun aDownloadIsResumedAndRemoved() =
        runTest {
            val path = "$DOWNLOADS/QBITTORRENT/movie"
            answer(listOf(client(DownloadClientType.QBITTORRENT)), download("Movie", ClientDownloadState.PAUSED))
            val files = listOf(
                ClientDownloadFile(0, "Movie.mkv", sizeBytes = 2_000_000, leftBytes = 1_000_000),
                ClientDownloadFile(1, "Sample.mkv", sizeBytes = 2_000_000, leftBytes = 2_000_000, isWanted = false),
            )
            server.bodies["$path/files"] = json.encodeToString(ClientDownloadFilesResponse(files))
            show()
            waitUntil { "Movie" in text() }
            button("Resume Movie").click()
            waitUntil { "POST $path/resume" in server.requests }
            assertContains(server.requests, "POST $path/resume")

            choose("Show files")
            waitUntil { "Movie.mkv" in text() }
            assertEquals(
                listOf("Movie.mkv2 MB · 50%", "Sample.mkv2 MB · Not downloaded"),
                root.all("dialog li").map { it.textContent },
            )
            button("Close").click()
            waitUntil { root.all("dialog").isEmpty() }

            choose("Remove")
            root.all("dialog button").single { it.textContent == "Remove" }.click()
            waitUntil { "DELETE $path" in server.requests }
            assertContains(server.requests, "DELETE $path")
        }
}
