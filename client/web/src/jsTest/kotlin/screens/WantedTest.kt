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
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportSourceId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.ReleaseSearchId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionHistoryResponse
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientStatus
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramFolder
import anystream.models.api.ProgramFolderSuggestion
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewCount
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewPage
import anystream.models.api.ProgramProfile
import anystream.models.api.ProgramSiteChoice
import anystream.models.api.ProgramSource
import anystream.models.api.ProgramSourcesResponse
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.WantedCount
import anystream.models.api.WantedEpisodeItem
import anystream.models.api.WantedEpisodesResponse
import anystream.models.api.WantedListItem
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import anystream.models.api.WantedVersion
import anystream.presentation.settings.things.FakeSites
import anystream.screens.settings.sections.AutomationContent
import anystream.screens.settings.sections.ProgramImportContent
import anystream.screens.settings.sections.findSource
import anystream.settle
import anystream.waitUntil
import io.ktor.websocket.Frame
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLButtonElement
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
import kotlin.time.Clock

private const val WANTED = "/api/wanted"
private const val AUTOMATION = "/api/automation"
private const val IMPORTS = "/api/admin/program-imports"

class WantedTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { content() } }
    }

    private fun text() = root.textContent.orEmpty()

    private fun buttons(name: String) =
        root.all("button").filter { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private suspend fun click(name: String) {
        waitUntil { buttons(name).any { !it.unsafeCast<HTMLButtonElement>().disabled } }
        buttons(name).last().click()
    }

    private suspend fun chooseEntry(
        menu: String,
        entry: String,
    ) {
        click(menu)
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent?.trim() == entry }.click()
    }

    /** The checkbox or radio button with this text. */
    private fun option(text: String) =
        root
            .all("label")
            .first { text in it.textContent.orEmpty() }
            .querySelector("input")
            .unsafeCast<HTMLInputElement>()

    private fun enter(
        index: Int,
        value: String,
    ) {
        val input = root.all("dialog input")[index].unsafeCast<HTMLInputElement>()
        input.value = value
        input.dispatchEvent(Event("input", EventInit(bubbles = true)))
    }

    private fun showWanted(
        state: WantedState,
        automation: AutomationInfo = AutomationInfo(AutomationMode.SUGGEST),
        permissions: Set<Permission> = setOf(Permission.ManageTorrents),
    ) {
        val movies = DownloadLibrary(LibraryId("movies"), "Movies", MediaKind.MOVIE, isSetUp = true)
        val suggestion = WantedSuggestion(
            searchId = ReleaseSearchId("s"),
            releaseTitle = "Varnholm.2020.1080p",
            quality = "1080p WEB-DL",
            sizeBytes = 6_200_000_000,
            foundAt = Clock.System.now(),
        )
        val status = WantedStatus(state, suggestion = suggestion.takeIf { state == WantedState.SUGGESTED })
        val version = WantedVersion(WantedVersionId("v"), movies.id, isMonitored = true, status = status)
        server.bodies[WANTED] = json.encodeToString(
            WantedListResponse(
                items = listOf(WantedListItem(MetadataId("m"), "Varnholm", 2020, "Movies", version)),
                counts = listOf(WantedCount(state, 1)),
            ),
        )
        server.bodies[AUTOMATION] = json.encodeToString(automation)
        server.bodies["/api/acquisitions"] = json.encodeToString(AcquisitionsResponse())
        server.bodies["/api/acquisitions/libraries"] = json.encodeToString(DownloadLibrariesResponse(listOf(movies)))
        server.bodies["/api/acquisitions/history"] = json.encodeToString(AcquisitionHistoryResponse())
        server.session.writePermissions(permissions)
        show { DownloadsScreen(DownloadsTab.WANTED) }
    }

    private fun answerWanted(vararg items: WantedListItem) {
        server.bodies[WANTED] =
            json.encodeToString(
                WantedListResponse(items.toList(), items.map { WantedCount(it.version.status!!.state, items.size) }.distinct()),
            )
    }

    /** That the downloads have changed. */
    private fun notify() {
        server.onNotifications = {
            incoming.send(Frame.Text(json.encodeToString(NotificationBatch(listOf(Notification.AcquisitionsChanged)))))
        }
        server.client.notifications.start()
    }

    @Test
    fun aSuggestionIsRejected() =
        runTest {
            showWanted(WantedState.SUGGESTED)
            waitUntil { "Varnholm.2020.1080p" in text() }
            assertContains(text(), "1080p WEB-DL, 6.2 GB")
            server.results["$WANTED/suggestions/s"] = ""
            click("Not this release")
            waitUntil { "DELETE $WANTED/suggestions/s" in server.requests }
            assertContains(server.requests, "DELETE $WANTED/suggestions/s")
            waitUntil { "This release isn't suggested for Varnholm again" in text() }
            assertContains(text(), "This release isn't suggested for Varnholm again")
        }

    @Test
    fun aSuggestionWithSeveralFilesAsksForOne() =
        runTest {
            showWanted(WantedState.SUGGESTED)
            waitUntil { "Varnholm.2020.1080p" in text() }
            server.conflicts["POST $WANTED/suggestions/s"] = json.encodeToString(FakeSites.files)
            server.results["$WANTED/suggestions/s"] = json.encodeToString(
                AcquisitionInfo(
                    id = AcquisitionId("a"),
                    protocol = DownloadProtocol.TORRENT,
                    metadataId = MetadataId("m"),
                    title = "Varnholm",
                    state = AcquisitionState.DOWNLOADING,
                    releaseTitle = "Varnholm.2020.1080p",
                    createdAt = Clock.System.now(),
                ),
            )
            click("Download")
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(text(), "There are 3 files for Varnholm.")
            root.all(".as-file-choice .as-thing-main").last().click()
            waitUntil { "Varnholm is being downloaded" in text() }
            assertContains(text(), "Varnholm is being downloaded")
            assertEquals(0, root.all("dialog").size)
            assertEquals(listOf("", "fileId=c"), server.queries)
        }

    @Test
    fun theNextMovieGetsTheFocus() =
        runTest {
            showWanted(WantedState.SUGGESTED)
            val first = json.decodeFromString<WantedListResponse>(server.bodies.getValue(WANTED)).items.single()
            val second = WantedListItem(MetadataId("n"), "Hollerup", 2021, "Movies", first.version)
            answerWanted(first, second)
            waitUntil { "Varnholm.2020.1080p" in text() }
            notify()
            waitUntil { "Hollerup" in text() }
            server.results["$WANTED/suggestions/s"] = ""
            server.beforeChange = { answerWanted(second) }
            val button = buttons("Not this release").first()
            button.focus()
            button.click()
            waitUntil { root.all("[aria-label='Wanted titles'] > li").size == 1 && document.activeElement?.tagName == "LI" }
            assertContains(document.activeElement?.textContent.orEmpty(), "Hollerup")
        }

    @Test
    fun aShowOpensItsEpisodes() =
        runTest {
            showWanted(WantedState.MISSING)
            val counts = listOf(WantedCount(WantedState.MISSING, 3))
            val version = WantedVersion(WantedVersionId("v"), LibraryId("shows"), isMonitored = true)
            val show = WantedListItem(MetadataId("show"), "Harbor", 2021, "Shows", version, MediaKind.TV, counts)
            server.bodies[WANTED] = json.encodeToString(WantedListResponse(listOf(show), counts))
            val episodes = listOf(1 to 1, 1 to 2, 2 to 5).map { (season, number) ->
                WantedEpisodeItem(MetadataId("s${season}e$number"), season, number, "Part $number", true, WantedStatus(WantedState.MISSING))
            }
            server.bodies["$WANTED/show/episodes"] = json.encodeToString(WantedEpisodesResponse(episodes))
            notify()
            waitUntil { "3 missing" in text() }
            click("Episodes of Harbor")
            waitUntil { "2 episodes missing" in text() }
            assertContains(text(), "S2 E5 · Part 5")
            assertFalse("S1 E1 · Part 1" in text())
            click("Episodes of Harbor Season 1")
            waitUntil { "S1 E1 · Part 1" in text() }
            server.results["$WANTED/search"] = "{}"
            chooseEntry("More for Harbor Season 1", "Search for this season")
            waitUntil { "POST $WANTED/search" in server.requests }
            assertContains(server.changes.last(), "s1e2")
            assertFalse("s2e5" in server.changes.last())
        }

    @Test
    fun aQuestionStaysWhenTheListChanges() =
        runTest {
            showWanted(WantedState.NO_DATE)
            waitUntil { "No release date yet" in text() }
            chooseEntry("More for Varnholm", "Search now")
            waitUntil { root.all("dialog").isNotEmpty() }
            answerWanted()
            notify()
            waitUntil { "Nothing here" in text() }
            assertContains(text(), "Nothing here")
            assertEquals(1, root.all("dialog").size)
            assertContains(text(), "The best release that is found is downloaded.")
        }

    @Test
    fun aPauseThatCannotBeEndedSaysSo() =
        runTest {
            showWanted(WantedState.MISSING, AutomationInfo(AutomationMode.ON, pausedAt = Clock.System.now()))
            server.refused = setOf("$AUTOMATION/resume")
            click("Resume")
            waitUntil { "Couldn't resume automatic downloads" in text() }
            assertContains(
                root
                    .all(".as-toast")
                    .single()
                    .textContent
                    .orEmpty(),
                "Couldn't resume automatic downloads",
            )
        }

    @Test
    fun aMovieThatIsNotReleasedIsOnlySearchedAfterAQuestion() =
        runTest {
            showWanted(WantedState.NO_DATE)
            waitUntil { "No release date yet" in text() }
            chooseEntry("More for Varnholm", "Search now")
            waitUntil { root.all("dialog").isNotEmpty() }
            settle()
            assertFalse("POST $WANTED/search" in server.requests)
            server.results["$WANTED/search"] = "{}"
            root.all("dialog button").last().click()
            waitUntil { "POST $WANTED/search" in server.requests }
            assertContains(server.changes.last(), "\"ignoresDate\":true")
        }

    @Test
    fun automaticDownloadsArePausedAndResumed() =
        runTest {
            showWanted(WantedState.MISSING)
            val paused = AutomationInfo(AutomationMode.SUGGEST, pausedAt = Clock.System.now())
            server.results["$AUTOMATION/pause"] = json.encodeToString(paused)
            server.results["$AUTOMATION/resume"] = json.encodeToString(AutomationInfo(AutomationMode.SUGGEST))
            // Like a real answer, which takes longer than showing the change.
            server.beforeChange = { settle(50) }
            chooseEntry("Automatic downloads", "Until I resume it")
            waitUntil { "Automatic downloads are paused" in text() }
            assertTrue(buttons("Automatic downloads").isEmpty())
            waitUntil { document.activeElement?.textContent?.trim() == "Resume" }
            assertEquals("Resume", document.activeElement?.textContent?.trim())
            click("Resume")
            waitUntil { "Automatic downloads are paused" !in text() }
            waitUntil { document.activeElement?.getAttribute("aria-label") == "Automatic downloads" }
            assertEquals("Automatic downloads", document.activeElement?.getAttribute("aria-label"))
            assertFalse("Automatic downloads are paused" in text())
        }

    @Test
    fun aClientThatCannotBeReachedIsShownForWantedMoviesToo() =
        runTest {
            showWanted(WantedState.SUGGESTED)
            val client = ClientStatus(
                DownloadClientId("home"),
                "Home",
                DownloadClientType.QBITTORRENT,
                DownloadProtocol.TORRENT,
                isWorking = false,
                problem = ClientDownloadsProblem.UNREACHABLE,
            )
            server.bodies["/api/acquisitions"] = json.encodeToString(AcquisitionsResponse(clients = listOf(client)))
            notify()
            waitUntil { "Home" in text() && "Varnholm.2020.1080p" in text() }
            assertContains(text(), "Home")
            assertContains(text(), "Varnholm.2020.1080p")
        }

    @Test
    fun turningThemOnShowsWhatIsMissing() =
        runTest {
            server.bodies[AUTOMATION] = json.encodeToString(AutomationInfo(AutomationMode.SUGGEST))
            server.bodies["$AUTOMATION/preview"] = json.encodeToString(AutomationPreview(312, 2_500_000_000_000, 1_100_000_000_000))
            server.results[AUTOMATION] = json.encodeToString(AutomationInfo(AutomationMode.ON))
            show { AutomationContent() }
            waitUntil { "Suggest" in text() }
            assertTrue(option("Suggest").checked)
            option("Downloads monitored movies").click()
            waitUntil { "312 monitored movies and episodes are missing" in text() }
            assertTrue(option("Only from now on").checked)
            assertFalse("PUT $AUTOMATION" in server.requests)
            option("Also the missing ones").click()
            waitUntil { option("Also the missing ones").checked }
            click("Turn on")
            waitUntil { root.all("dialog").isEmpty() }
            assertContains(server.changes.last(), "\"includesMissing\":true")
        }

    @Test
    fun turningThemOnTellsThatPresentFilesAreReplaced() =
        runTest {
            server.bodies[AUTOMATION] = json.encodeToString(AutomationInfo(AutomationMode.SUGGEST))
            server.bodies["$AUTOMATION/preview"] = json.encodeToString(AutomationPreview(upgradeCount = 400))
            show { AutomationContent() }
            waitUntil { "Suggest" in text() }
            option("Downloads monitored movies").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(text(), "400 movies and episodes in your library could get a better file.")
            assertContains(text(), "Theirs are replaced when one is found.")
            assertFalse("Only from now on" in text())
            assertFalse("PUT $AUTOMATION" in server.requests)
        }

    @Test
    fun theSettingNeedsThePermissionForDownloads() =
        runTest {
            server.bodies[AUTOMATION] = ""
            server.forbidden = setOf(AUTOMATION)
            show { AutomationContent() }
            waitUntil { "permission" in text() }
            assertContains(text(), "You need the permission to manage downloads for this.")
            assertEquals(0, root.all("button").size)
        }

    @Test
    fun moviesAreImportedStepByStep() =
        runTest {
            val library = LibraryId("movies")
            server.bodies[IMPORTS] = json.encodeToString(ProgramSourcesResponse())
            server.results["$IMPORTS/connect"] = json.encodeToString(
                ProgramConnectionInfo(
                    connectionId = "c",
                    program = ImportProgram.RADARR,
                    name = "Radarr",
                    folders = listOf(
                        ProgramFolder("/movies", 12, listOf(ProgramFolderSuggestion("/media/movies", library, "Movies", 20, 20))),
                    ),
                    profiles = listOf(ProgramProfile(4, "HD", 12, notImported = listOf("x", "y"))),
                    seedingCount = 3,
                    seedingBytes = 1_000_000_000,
                ),
            )
            server.bodies["/api/quality-profiles"] = json.encodeToString(QualityProfilesResponse(emptyList()))
            server.results["$IMPORTS/preview"] = ""
            server.bodies["$IMPORTS/preview"] = json.encodeToString(
                ProgramPreview(
                    id = "p",
                    program = ImportProgram.RADARR,
                    titleCounts = listOf(ProgramPreviewCount(ProgramPreviewGroup.NEW, 12)),
                ),
            )
            val item = ProgramPreviewItem("m1", ImportRecordKind.MOVIE, ProgramPreviewGroup.NEW, "Varnholm", 2020)
            server.bodies["$IMPORTS/preview/titles"] = json.encodeToString(ProgramPreviewPage(listOf(item)))
            server.results["$IMPORTS/preview/import"] = ""
            show { ProgramImportContent() }
            click("Import from Radarr, Sonarr or Prowlarr")
            waitUntil { root.all("dialog input").size == 2 }
            enter(0, "http://radarr.test")
            enter(1, "secret")
            click("Connect")
            waitUntil { "20 of 20 files found" in text() }
            assertContains(text(), "3 torrents still seed")
            click("Next")
            waitUntil { "Prefers or avoids 2 formats. They aren't imported." in text() }
            click("Next")
            waitUntil { "Varnholm (2020)" in text() }
            assertContains(text(), "12 of 12 selected")
            assertContains(text(), "Radarr keeps taking care of these movies until you switch over.")
            option("Varnholm (2020)").click()
            waitUntil { "11 of 12 selected" in text() }
            root.all("dialog button[type=submit]").single().click()
            waitUntil { "POST $IMPORTS/preview/import" in server.requests }
            assertContains(server.changes.last(), "\"deselected\":[\"m1\"]")
        }

    @Test
    fun theConnectedProgramIsNotMistakenForOneWithItsName() {
        val sources = listOf("a", "b").map { id -> ProgramSource(ImportSourceId(id), ImportProgram.RADARR, "Radarr", "http://$id.test") }
        assertEquals(ImportSourceId("b"), sources.findSource(ImportSourceId("b"), "Radarr")?.id)
        assertNull(sources.findSource(ImportSourceId("c"), "Radarr"))
        assertNull(sources.findSource(id = null, name = "Radarr"))
        assertEquals(ImportSourceId("a"), sources.take(1).findSource(id = null, name = "Radarr")?.id)
    }

    @Test
    fun showsAreImportedWithTheirEpisodes() =
        runTest {
            server.bodies[IMPORTS] = json.encodeToString(ProgramSourcesResponse())
            server.results["$IMPORTS/connect"] = json.encodeToString(
                ProgramConnectionInfo(
                    connectionId = "c",
                    program = ImportProgram.SONARR,
                    name = "Sonarr",
                    folders = listOf(
                        ProgramFolder(
                            path = "/tv",
                            titleCount = 12,
                            suggestions = listOf(ProgramFolderSuggestion("/media/tv", LibraryId("shows"), "Shows", 20, 20)),
                            episodeCount = 340,
                        ),
                    ),
                ),
            )
            server.bodies["/api/quality-profiles"] = json.encodeToString(QualityProfilesResponse(emptyList()))
            server.results["$IMPORTS/preview"] = ""
            server.bodies["$IMPORTS/preview"] = json.encodeToString(
                ProgramPreview(
                    id = "p",
                    program = ImportProgram.SONARR,
                    titleCounts = listOf(ProgramPreviewCount(ProgramPreviewGroup.NEW, 12)),
                    unknownSourceCount = 9,
                ),
            )
            val item = ProgramPreviewItem(
                key = "s1",
                kind = ImportRecordKind.SHOW,
                group = ProgramPreviewGroup.NEW,
                title = "Harbor",
                notes = listOf("S1 E3 has another date."),
                noteCount = 3,
            )
            val same = ProgramPreviewItem("s2", ImportRecordKind.SHOW, ProgramPreviewGroup.UNCHANGED, "Winter Bakery")
            server.bodies["$IMPORTS/preview/titles"] = json.encodeToString(ProgramPreviewPage(listOf(item, same)))
            show { ProgramImportContent() }
            click("Import from Radarr, Sonarr or Prowlarr")
            waitUntil { root.all("dialog input").size == 2 }
            click("Sonarr")
            enter(0, "http://sonarr.test")
            enter(1, "secret")
            click("Connect")
            waitUntil { "12 shows · 340 episodes" in text() }
            click("Next")
            settle()
            click("Next")
            waitUntil { "Harbor" in text() }
            assertContains(text(), "Sonarr keeps taking care of these shows until you switch over.")
            assertContains(text(), "9 files without a known source. They aren't replaced automatically.")
            assertContains(text(), "Winter BakeryAnyStream has it already.")
            assertFalse("S1 E3 has another date." in text())
            click("Show the episodes of Harbor")
            waitUntil { "S1 E3 has another date." in text() }
            assertContains(text(), "and 2 more")
            // It only opens them.
            assertTrue(option("Harbor").checked)
        }

    @Test
    fun aSiteThatNobodyKnowsIsChosen() =
        runTest {
            server.bodies[IMPORTS] = json.encodeToString(ProgramSourcesResponse())
            server.results["$IMPORTS/connect"] = json.encodeToString(
                ProgramConnectionInfo(connectionId = "c", program = ImportProgram.PROWLARR, name = "Prowlarr"),
            )
            server.results["$IMPORTS/preview"] = ""
            server.bodies["/api/release-providers/catalog"] = json.encodeToString(FakeSites.catalog)

            fun site(
                id: Int,
                title: String,
                chosen: String?,
                vararg choices: ProgramSiteChoice,
            ) = ProgramPreviewItem(
                key = "site:$id",
                kind = ImportRecordKind.SITE,
                group = if (chosen == null) ProgramPreviewGroup.NOT_POSSIBLE else ProgramPreviewGroup.NEW,
                title = title,
                siteChoices = choices.toList(),
                chosenSite = chosen,
                siteId = id,
            )

            fun answer(
                twin: String?,
                harbor: String?,
            ) {
                val two = arrayOf(ProgramSiteChoice("twin-api", "Twin Harbor (API)"), ProgramSiteChoice("twin-html", "Twin Harbor (Pages)"))
                val sites = listOf(site(1, "Twin", twin, *two), site(2, "Harbor", harbor))
                server.bodies["$IMPORTS/preview"] = json.encodeToString(ProgramPreview("p", ImportProgram.PROWLARR, others = sites))
                server.bodies["$IMPORTS/preview/titles"] = json.encodeToString(ProgramPreviewPage())
            }
            answer(twin = null, harbor = null)
            show { ProgramImportContent() }
            click("Import from Radarr, Sonarr or Prowlarr")
            waitUntil { root.all("dialog input").size == 2 }
            click("Prowlarr")
            enter(0, "http://prowlarr.test")
            enter(1, "secret")
            click("Connect")
            waitUntil { root.all("[aria-label='Site for Twin']").isNotEmpty() }
            assertTrue(option("Twin").disabled)
            answer(twin = "twin-html", harbor = null)
            // The first one only says that nothing is chosen.
            root.all("[aria-label='Site for Twin']").single().unsafeCast<HTMLSelectElement>().apply {
                selectedIndex = 2
                dispatchEvent(Event("change", EventInit(bubbles = true)))
            }
            waitUntil { root.all("dialog input:checked").size == 1 }
            assertContains(server.changes.last(), "\"sites\":{\"1\":\"twin-html\"}")
            waitUntil { document.activeElement?.getAttribute("aria-label") == "Site for Twin" }

            click("Choose the site for Harbor")
            waitUntil { root.all("dialog .as-thing-main").isNotEmpty() }
            // Its name is searched at once.
            assertEquals(2, root.all("dialog .as-thing-main").size)
            answer(twin = "twin-html", harbor = "twin-api")
            root.all("dialog .as-thing-main").first().click()
            waitUntil { "Choose another site" in text() }
            assertContains(server.changes.last(), "\"sites\":{\"1\":\"twin-html\",\"2\":\"twin-api\"}")
            waitUntil { document.activeElement?.getAttribute("aria-label") == "Choose the site for Harbor" }
            assertEquals(2, root.all("dialog input:checked").size)
        }

    @Test
    fun anotherAddressIsShownBeforeAnythingIsImported() =
        runTest {
            val warning = "Radarr was at http://old.test until now. The new address is http://radarr.test."
            server.bodies[IMPORTS] = json.encodeToString(ProgramSourcesResponse())
            server.results["$IMPORTS/connect"] = json.encodeToString(
                ProgramConnectionInfo(connectionId = "c", program = ImportProgram.RADARR, name = "Radarr"),
            )
            server.bodies["/api/quality-profiles"] = json.encodeToString(QualityProfilesResponse(emptyList()))
            server.results["$IMPORTS/preview"] = ""
            server.bodies["$IMPORTS/preview"] = json.encodeToString(
                ProgramPreview("p", ImportProgram.RADARR, asksIfSame = true, warnings = listOf(warning)),
            )
            show { ProgramImportContent() }
            click("Import from Radarr, Sonarr or Prowlarr")
            waitUntil { root.all("dialog input").size == 2 }
            enter(0, "http://radarr.test")
            enter(1, "secret")
            click("Connect")
            waitUntil { root.all("dialog button").any { it.textContent == "Next" } }
            click("Next")
            waitUntil { root.all("dialog button").any { it.textContent == "Next" } }
            click("Next")
            waitUntil { "Is this the same Radarr?" in text() }
            assertContains(text(), warning)
            assertFalse("Many movies are different" in text())
            assertFalse(server.requests.any { it.endsWith("/preview/import") })
        }

    @Test
    fun switchingOverNeedsTheOtherProgramToBeOff() =
        runTest {
            val source = ProgramSource(ImportSourceId("src"), ImportProgram.RADARR, "Radarr", "http://radarr.test", managedCount = 20)
            server.bodies[IMPORTS] = json.encodeToString(ProgramSourcesResponse(listOf(source)))
            server.bodies["$IMPORTS/src/handover"] =
                json.encodeToString(
                    ProgramHandoverInfo(
                        managedCount = 20,
                        missingCount = 3,
                        goneCount = 2,
                        upgradeCount = 4,
                        hasRecentImport = true,
                        isAnswering = true,
                    ),
                )
            server.results["$IMPORTS/src/handover"] = ""
            server.bodies[AUTOMATION] = json.encodeToString(AutomationInfo(AutomationMode.SUGGEST))
            show { ProgramImportContent() }
            click("Switch over from Radarr")
            waitUntil { "Radarr no longer downloads movies" in text() }
            val confirm = root.all("dialog button[type=submit]").single().unsafeCast<HTMLButtonElement>()
            assertTrue(confirm.disabled)
            assertContains(
                text(),
                "4 movies could get a better file. Automatic downloads are set to Suggest, so you choose each release yourself.",
            )
            assertFalse("At most 2 an hour" in text())
            assertContains(text(), "The files of 2 movies weren't found. They count as deleted and aren't downloaded again.")
            assertEquals(
                "/settings/downloads#downloads.automatic",
                root.all("dialog a").single { it.textContent == "Change automatic downloads" }.getAttribute("href"),
            )
            option("Radarr no longer downloads movies").click()
            waitUntil { !confirm.disabled }
            confirm.click()
            waitUntil { "POST $IMPORTS/src/handover" in server.requests }
            assertContains(server.changes.last(), "\"isTurnedOff\":true")
        }
}
