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
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.MetadataId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientSettings
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.DownloadClientsResponse
import anystream.models.api.LibraryImportsResponse
import anystream.models.api.PathMapping
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

private const val CLIENTS = "/api/download-clients"

class DownloadsSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val confirm = window.asDynamic().confirm
    private var composition: Composition? = null
    private val torrents = DownloadClientInfo(
        id = DownloadClientId("torrents"),
        settings = DownloadClientSettings(
            type = DownloadClientType.QBITTORRENT,
            name = "Torrents",
            url = "http://qbittorrent.test",
            username = "admin",
            pathMappings = listOf(PathMapping("/downloads", "/mnt/downloads")),
            ratioGoal = 2.0,
            startLimitMinutes = 5,
        ),
        hasSecret = true,
    )

    @AfterTest
    fun cleanUp() {
        window.asDynamic().confirm = confirm
        composition?.dispose()
        root.remove()
    }

    private suspend fun show(vararg clients: DownloadClientInfo) {
        server.bodies[CLIENTS] = json.encodeToString(DownloadClientsResponse(clients.toList()))
        server.results["$CLIENTS/check"] = json.encodeToString(DownloadClientCheck(isWorking = true, version = "5.1"))
        server.bodies["/api/library-imports"] = json.encodeToString(LibraryImportsResponse())
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { DownloadsSection() } }
        waitUntil { root.all("form, ul[aria-label='Download clients'] li").isNotEmpty() }
    }

    private fun text() = root.textContent.orEmpty()

    private fun button(name: String) = root.all("button").single { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private fun field(label: String) =
        root.all("form label").single { it.textContent.orEmpty().startsWith(label) }.querySelector("input") as HTMLInputElement

    private suspend fun enter(
        label: String,
        value: String,
    ) {
        val field = field(label)
        field.value = value
        field.dispatchEvent(Event("input", EventInit(bubbles = true)))
        waitUntil { field(label).value == value }
    }

    private fun sent() = json.decodeFromString<DownloadClientBody>(server.changes.first())

    private suspend fun choose(entry: String) {
        button("More options for Torrents").click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent?.trim() == entry }.click()
    }

    @Test
    fun theFirstClientIsAddedAndTested() =
        runTest {
            val saved = DownloadClientInfo(
                DownloadClientId("new"),
                DownloadClientSettings(DownloadClientType.SABNZBD, "SABnzbd", url = "http://sab.test"),
                hasSecret = true,
            )
            show()
            val type = root.all("form select").first() as HTMLSelectElement
            type.selectedIndex = DownloadClientType.SABNZBD.ordinal
            type.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { "For Usenet" in text() }
            enter("Address", "http://sab.test")
            waitUntil { field("API key").value.isEmpty() }
            assertTrue(button("Save").hasAttribute("disabled"))
            enter("API key", "test-key")
            waitUntil { !button("Save").hasAttribute("disabled") }

            server.results[CLIENTS] = json.encodeToString(saved)
            server.bodies[CLIENTS] = json.encodeToString(DownloadClientsResponse(listOf(saved)))
            button("Save").click()
            waitUntil { "Connected to SABnzbd 5.1" in text() }
            assertContains(text(), "Connected to SABnzbd 5.1")
            assertContains(server.requests, "POST $CLIENTS")
            val body = sent()
            assertEquals(DownloadClientType.SABNZBD, body.settings.type)
            assertEquals("SABnzbd", body.settings.name)
            assertEquals("anystream", body.settings.category)
            assertNull(body.settings.username)
            assertEquals("test-key", body.secret)
        }

    @Test
    fun aChangeKeepsThePasswordAndWhatIsNotInTheForm() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            assertEquals("", field("Password").value)
            enter("Address", "http://qbittorrent.test/web")
            // An emptied field is like one that was never touched.
            enter("Password", "a")
            enter("Password", "")
            server.results["$CLIENTS/torrents"] = json.encodeToString(torrents)
            button("Save").click()
            waitUntil { root.all("form").isEmpty() }
            assertContains(server.requests, "PUT $CLIENTS/torrents")
            val body = sent()
            assertNull(body.secret)
            assertEquals("http://qbittorrent.test/web", body.settings.url)
            assertEquals("admin", body.settings.username)
            assertEquals(torrents.settings.pathMappings, body.settings.pathMappings)
            assertEquals(2.0, body.settings.ratioGoal)
            assertEquals(5, body.settings.startLimitMinutes)
        }

    @Test
    fun theSavedPasswordIsOnlyForItsServer() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            assertContains(field("Password").placeholder, "Saved")
            enter("Address", "http://other.test")
            waitUntil { "again" in field("Password").placeholder }
            assertContains(field("Password").placeholder, "again")

            enter("Address", "http://QBittorrent.test:80/")
            waitUntil { "Saved" in field("Password").placeholder }
            assertContains(field("Password").placeholder, "Saved")
        }

    @Test
    fun aClientThatIsTurnedOffMeanwhileStaysOff() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            val off = DownloadClientInfo(
                torrents.id,
                DownloadClientSettings(
                    DownloadClientType.QBITTORRENT,
                    "Torrents",
                    isEnabled = false,
                    url = "http://qbittorrent.test",
                    username = "admin",
                ),
                hasSecret = true,
            )
            server.bodies[CLIENTS] = json.encodeToString(DownloadClientsResponse(listOf(off)))
            server.results["$CLIENTS/torrents"] = json.encodeToString(off)
            choose("Turn off")
            waitUntil { root.all(".badge").isNotEmpty() && !button("Edit Torrents").hasAttribute("disabled") }
            button("Save").click()
            waitUntil { server.changes.size == 2 }
            assertFalse(json.decodeFromString<DownloadClientBody>(server.changes.last()).settings.isEnabled)
        }

    @Test
    fun whatWasSavedIsShownAtOnce() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            val renamed = DownloadClientInfo(
                torrents.id,
                DownloadClientSettings(
                    DownloadClientType.QBITTORRENT,
                    "Attic",
                    isEnabled = false,
                    url = "http://qbittorrent.test",
                    username = "admin",
                ),
                hasSecret = true,
            )
            server.results["$CLIENTS/torrents"] = json.encodeToString(renamed)
            // The list can't be loaded anymore.
            server.bodies -= CLIENTS
            button("Save").click()
            waitUntil { root.all("form").isEmpty() }
            assertContains(
                root
                    .all("ul[aria-label='Download clients'] li")
                    .single()
                    .textContent
                    .orEmpty(),
                "Attic",
            )
        }

    @Test
    fun usenetHasNoFolderOfItsOwn() =
        runTest {
            val settings = DownloadClientSettings(DownloadClientType.SABNZBD, "Usenet", url = "http://sab.test", folder = "/downloads")
            val usenet = DownloadClientInfo(DownloadClientId("usenet"), settings, hasSecret = true)
            show(usenet)
            button("Edit Usenet").click()
            waitUntil { root.all("form").isNotEmpty() }
            button("Advanced").click()
            waitUntil { "Path mapping" in text() }
            assertFalse("Download folder" in text())
            server.results["$CLIENTS/usenet"] = json.encodeToString(usenet)
            button("Save").click()
            waitUntil { server.changes.isNotEmpty() }
            assertNull(sent().settings.folder)
        }

    @Test
    fun aSavedPasswordIsNotUsedAsAnApiKey() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            assertFalse(button("Save").hasAttribute("disabled"))
            val login = root.all("form select").single() as HTMLSelectElement
            login.selectedIndex = 1
            login.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { button("Save").hasAttribute("disabled") }
            assertTrue(button("Save").hasAttribute("disabled"))
        }

    @Test
    fun aPathMappingNeedsBothFolders() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            button("Advanced").click()
            waitUntil { root.all(".as-path-mapping").isNotEmpty() }
            assertEquals("/downloads", field("Path in qBittorrent").value)
            enter("Path on this server", "")
            button("Save").click()
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            assertContains(text(), "Enter both folders for each path mapping.")
            assertTrue(server.changes.isEmpty())

            button("Remove path mapping").click()
            waitUntil { root.all(".as-path-mapping").isEmpty() }
            server.results["$CLIENTS/torrents"] = json.encodeToString(torrents)
            button("Save").click()
            waitUntil { server.changes.isNotEmpty() }
            assertEquals(emptyList(), sent().settings.pathMappings)
        }

    @Test
    fun theSeedingGoalIsEnteredInDays() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            button("Advanced").click()
            waitUntil { "Seed until this ratio" in text() }
            assertEquals("2", field("Seed until this ratio").value)
            enter("Seed for this many days", "many")
            button("Save").click()
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            assertContains(text(), "Enter a number above 0 for each seeding goal")
            assertTrue(server.changes.isEmpty())

            enter("Seed until this ratio", "")
            enter("Seed for this many days", "1,5")
            server.results["$CLIENTS/torrents"] = json.encodeToString(torrents)
            button("Save").click()
            waitUntil { server.changes.isNotEmpty() }
            assertNull(sent().settings.ratioGoal)
            assertEquals(36 * 60, sent().settings.seedMinutesGoal)
            // What the form doesn't have stays.
            assertEquals(5, sent().settings.startLimitMinutes)
        }

    @Test
    fun torrentsAreNotSeededAnymore() =
        runTest {
            show(torrents)
            button("Edit Torrents").click()
            waitUntil { root.all("form").isNotEmpty() }
            button("Advanced").click()
            waitUntil { "After the download" in text() }
            assertFalse("Also for private trackers" in text())
            val choice = root.all("form select").single { "Don't seed" in it.textContent.orEmpty() } as HTMLSelectElement
            choice.selectedIndex = 1
            choice.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { "Also for private trackers" in text() }
            assertContains(text(), "can cost you your account there")
            assertFalse("Seed until this ratio" in text())

            server.results["$CLIENTS/torrents"] = json.encodeToString(torrents)
            button("Save").click()
            waitUntil { server.changes.isNotEmpty() }
            assertFalse(sent().settings.seeds)
            // Private trackers need their own switch.
            assertTrue(sent().settings.seedsPrivate)
            assertEquals(2.0, sent().settings.ratioGoal)
        }

    @Test
    fun turningAClientOffKeepsWhetherItSeeds() =
        runTest {
            val unseeded = DownloadClientInfo(
                torrents.id,
                DownloadClientSettings(
                    DownloadClientType.QBITTORRENT,
                    "Torrents",
                    url = "http://qbittorrent.test",
                    seeds = false,
                    seedsPrivate = false,
                ),
                hasSecret = true,
            )
            show(unseeded)
            server.results["$CLIENTS/torrents"] = json.encodeToString(unseeded)
            choose("Turn off")
            waitUntil { server.changes.isNotEmpty() }
            assertFalse(sent().settings.isEnabled)
            assertFalse(sent().settings.seeds)
            assertFalse(sent().settings.seedsPrivate)
        }

    @Test
    fun aTestShowsWarnings() =
        runTest {
            show(torrents)
            server.results["$CLIENTS/check"] = json.encodeToString(
                DownloadClientCheck(
                    isWorking = true,
                    version = "5.1",
                    folder = "/downloads",
                    warnings = listOf(DownloadClientWarning(DownloadClientWarningKind.FOLDER_NOT_FOUND, path = "/downloads")),
                ),
            )
            button("Test Torrents").click()
            waitUntil { root.all("ul[aria-label=Warnings] li").isNotEmpty() }
            assertContains(text(), "Connected to Torrents 5.1")
            assertContains(
                root
                    .all("ul[aria-label=Warnings] li")
                    .single()
                    .textContent
                    .orEmpty(),
                "can't find the folder /downloads",
            )
            assertEquals(DownloadClientId("torrents"), sent().id)
            assertNull(sent().secret)
        }

    @Test
    fun aTestThatFailsSaysWhy() =
        runTest {
            show(torrents)
            server.results["$CLIENTS/check"] =
                json.encodeToString(DownloadClientCheck(isWorking = false, problem = ClientDownloadsProblem.UNREACHABLE))
            button("Test Torrents").click()
            waitUntil { "Couldn't connect to Torrents" in text() }
            assertContains(text(), "Couldn't connect to Torrents. Make sure it's running and the address is correct.")
        }

    @Test
    fun aClientIsTurnedOffAndDeleted() =
        runTest {
            show(torrents)
            server.results["$CLIENTS/torrents"] = json.encodeToString(torrents)
            choose("Turn off")
            waitUntil { "PUT $CLIENTS/torrents" in server.requests }
            assertFalse(sent().settings.isEnabled)
            assertNull(sent().secret)
            waitUntil { !button("Edit Torrents").hasAttribute("disabled") && root.all("[role=menuitem]").isEmpty() }

            val downloads = listOf(AcquisitionState.DOWNLOADING, AcquisitionState.SEEDING).map { state ->
                AcquisitionInfo(
                    id = AcquisitionId(state.name),
                    protocol = null,
                    clientId = DownloadClientId("torrents"),
                    metadataId = MetadataId("movie"),
                    state = state,
                    releaseTitle = "Release",
                    createdAt = Instant.fromEpochSeconds(0),
                )
            }
            server.bodies["/api/acquisitions"] = json.encodeToString(AcquisitionsResponse(downloads))
            var question = ""
            window.asDynamic().confirm = { text: String ->
                question = text
                true
            }
            choose("Delete")
            waitUntil { "DELETE $CLIENTS/torrents" in server.requests }
            assertContains(server.requests, "DELETE $CLIENTS/torrents")
            assertContains(question, "1 unfinished download won't be added to your library.")
        }

    @Test
    fun aSecondTorrentClientReplacesTheFirst() =
        runTest {
            show(torrents)
            button("Add a download client").click()
            waitUntil { root.all("form").isNotEmpty() }
            // Usenet comes first, as there is a client for torrents already.
            assertContains(text(), "For Usenet")
            assertFalse("Saving turns off" in text())
            val type = root.all("form select").first() as HTMLSelectElement
            type.selectedIndex = DownloadClientType.QBITTORRENT.ordinal
            type.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { "Saving turns off Torrents" in text() }
            assertContains(text(), "Saving turns off Torrents, as only one client for torrents can be on.")
        }
}
