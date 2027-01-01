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
import anystream.components.activity.ProblemGroups
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.api.ItemListView
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.ProblemCountsView
import anystream.models.api.ProblemFileEpisode
import anystream.models.api.ProblemFileView
import anystream.models.api.ProblemGroupBody
import anystream.models.api.ProblemGroupDetailView
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupMatchBody
import anystream.models.api.ProblemGroupResult
import anystream.models.api.ProblemGroupTitle
import anystream.models.api.ProblemGroupView
import anystream.models.api.ProblemRetryBody
import anystream.models.api.ProblemSectionView
import anystream.screens.admin.ItemDrillIn
import anystream.screens.admin.ItemsTab
import anystream.screens.admin.ProblemFolderScreen
import anystream.screens.admin.ProblemFolders
import anystream.screens.admin.folderPageOf
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

private const val PATH = "/api/activity/problems/groups"
private val SHOW = ProblemGroupView(
    name = "Justice League",
    libraryId = LibraryId("tv"),
    libraryName = "TV shows",
    mediaKind = MediaKind.TV,
    files = 42,
    problems = mapOf(ProblemCode.UNCERTAIN_MATCH to 2, ProblemCode.NEEDS_EPISODE to 40),
    directoryId = DirectoryId("league"),
    seasons = listOf(1, 3),
    title = ProblemGroupTitle(MetadataId("title"), "Justice League", 2001, "wire:tv:1"),
)

class ProblemFoldersTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        content: @Composable () -> Unit,
        group: ProblemGroupView = SHOW,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            val file = SHOW.copy(
                name = "Pilot.mkv",
                files = 1,
                problems = mapOf(ProblemCode.NO_MATCH to 1),
                directoryId = null,
                mediaLinkId = MediaLinkId("pilot"),
                seasons = emptyList(),
                title = null,
            )
            server.bodies[PATH] = json.encodeToString(ProblemGroupListView(listOf(SHOW, file), total = 2, files = 43))
            server.bodies["$PATH/league"] = json.encodeToString(
                ProblemGroupDetailView(
                    group = group,
                    path = "/tv/Justice League",
                    filesTotal = 66,
                    sections = listOf(
                        ProblemSectionView(
                            key = "Season 1/",
                            name = "Season 1",
                            files = 2,
                            unfinished = 0,
                            filesTotal = 26,
                            problems = mapOf(ProblemCode.UNCERTAIN_MATCH to 2),
                            isOneSeason = true,
                        ),
                        ProblemSectionView(
                            key = "Season 3/",
                            name = "Season 3",
                            files = 40,
                            unfinished = 40,
                            filesTotal = 40,
                            problems = mapOf(ProblemCode.NEEDS_EPISODE to 40),
                            isOneSeason = true,
                        ),
                        ProblemSectionView(
                            key = "Complete Series/",
                            name = "Complete Series",
                            files = 9,
                            unfinished = 0,
                            filesTotal = 9,
                            problems = mapOf(ProblemCode.UNCERTAIN_MATCH to 9),
                        ),
                    ),
                ),
            )
            server.bodies["$PATH/league/files"] = json.encodeToString(
                listOf(
                    ProblemFileView(MediaLinkId("e1"), "S03E01.mkv", listOf(ProblemCode.NEEDS_EPISODE), title = "Justice League"),
                    ProblemFileView(
                        MediaLinkId("e2"),
                        "S03E02.mkv",
                        listOf(ProblemCode.UNCERTAIN_MATCH),
                        title = "Justice League",
                        episode = ProblemFileEpisode(1, 2, "For the Man Who Has Everything"),
                    ),
                ),
            )
            server.bodies["$PATH/league/matches"] = json.encodeToString(
                listOf(ItemMatchCandidate("wire:tv:2", "Justice League Unlimited", 2004, null, null, MediaKind.TV)),
            )
            composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
            waitUntil { group.name in text() }
            block()
        }

    private fun text() = document.body!!.textContent.orEmpty()

    private fun click(
        label: String,
        within: String = "",
    ) = root.all("$within button").first { (it.getAttribute("aria-label") ?: it.textContent) == label }.click()

    @Test
    fun foldersAreListedWithTheirProblemsAndOpened() =
        check({ ProblemFolders(directoryId = null, problem = null) }) {
            assertContains(text(), "2 folders · 43 files")
            assertContains(text(), "Matched with Justice League (2001) · TV shows")
            assertContains(text(), "Seasons 1, 3")
            assertContains(text(), "Check the show and season")
            root.all("[role=link]").forEach { it.click() }
            assertEquals(listOf("/settings/overview/files/problems/league", "/settings/overview/files/pilot"), router.opened.toList())
        }

    @Test
    fun filesLeadBackToTheFolderTheyWereOpenedFrom() =
        check({ ProblemFolderScreen(DirectoryId("league")) }) {
            root.all("button").first { "Season 3 · 40 of 40 files" in it.textContent.orEmpty() }.click()
            waitUntil { "S03E01.mkv" in text() }
            assertContains(text(), "Episode not found · Matched with Justice League")
            assertContains(text(), "Match may be wrong · Matched with S1 E2 · For the Man Who Has Everything")
            val address = root
                .all("a")
                .first { it.textContent == "S03E01.mkv" }
                .getAttribute("href")
                .orEmpty()
            assertEquals("/settings/overview/files/e1?from=problems/league", address)
            assertEquals("problems/league", folderPageOf("https://test.invalid$address"))
            assertNull(folderPageOf("https://test.invalid/settings/overview/files/e1"))
            assertNull(folderPageOf("https://test.invalid/settings/overview/files/e1?from=../../logout"))

            composition?.dispose()
            composition = renderComposable(root) {
                FakeApp(server.client, router) { ItemDrillIn(MediaLinkId("e1"), from = "problems/league") }
            }
            click("Folder")
            assertEquals("/settings/overview/files/problems/league", router.opened.last())
        }

    @Test
    fun filesWithoutARecordedProblemAreListed(): TestResult {
        val file = ItemSummaryView(
            mediaLinkId = MediaLinkId("canceled"),
            filePath = "/tv/Dark/S01E01.mkv",
            metadataId = null,
            metadataTitle = null,
            libraryId = LibraryId("tv"),
            libraryName = "TV shows",
            lifecycleState = LifecycleState.SCANNED,
            verbState = ItemVerbState.UNMATCHED,
            lifecycleUpdatedAt = 1,
        )
        server.bodies["/api/activity/items"] = json.encodeToString(ItemListView(listOf(file)))
        return check({
            Text(SHOW.name)
            ProblemFolders(DirectoryId("root"), problem = null, from = "folders/root")
        }) {
            server.bodies[PATH] = json.encodeToString(ProblemGroupListView(emptyList()))
            server.client.activityStore.invalidate()
            waitUntil { "S01E01.mkv" in text() }
            assertFalse("No files need attention" in text())
            root.all("[role=link]").single().click()
            assertEquals("/settings/overview/files/canceled?from=folders/root", router.opened.last())
        }
    }

    @Test
    fun allFilesWithAProblemAreRetriedWithOneRequest(): TestResult {
        server.bodies["/api/activity/problems"] = json.encodeToString(
            ProblemCountsView(mapOf(ProblemCode.PROBE_FAILED to 300, ProblemCode.NEEDS_EPISODE to 20, ProblemCode.UNCERTAIN_MATCH to 7)),
        )
        server.results["/api/activity/problems/retry"] = json.encodeToString(ProblemGroupResult(298, skipped = 2))
        return check({
            Text(SHOW.name)
            ProblemGroups(directoryId = DirectoryId("root"), onSelect = {})
        }) {
            waitUntil { "Retry all 300" in text() }
            assertContains(text(), "Retry all 20")
            assertFalse("Retry all 7" in text())
            click("Retry all 300")
            waitUntil { "Retrying 298 files" in text() }
            assertContains(text(), "2 files skipped")
            assertEquals(
                ProblemRetryBody(ProblemCode.PROBE_FAILED, directoryId = DirectoryId("root")),
                json.decodeFromString<ProblemRetryBody>(server.changes.single()),
            )
        }
    }

    @Test
    fun countsThatDidNotLoadCanBeLoadedAgain() =
        check({
            Text(SHOW.name)
            ProblemGroups(onSelect = {})
        }) {
            waitUntil { "Couldn't load the problems." in text() }
            assertContains(text(), "Couldn't load the problems.")
            server.bodies["/api/activity/problems"] = json.encodeToString(ProblemCountsView(mapOf(ProblemCode.PROBE_FAILED to 300)))
            click("Try again")
            waitUntil { "Retry all 300" in text() }
            assertContains(text(), "Retry all 300")
            assertFalse("Couldn't load the problems." in text())
        }

    @Test
    fun theFilesOfOneFolderLeadToThoseOfAllFolders() =
        runTest {
            val original = window.location.pathname + window.location.search
            server.bodies["/api/activity/problems"] = json.encodeToString(ProblemCountsView(emptyMap()))
            server.bodies["/api/activity/items"] = json.encodeToString(ItemListView(emptyList()))
            window.history.replaceState(null, "", "/files?directoryId=league&view=files")
            try {
                composition = renderComposable(root) { FakeApp(server.client, router) { ItemsTab() } }

                fun reads() = server.reads.filter { it.startsWith("/api/activity/items?") }
                waitUntil { reads().isNotEmpty() }
                assertContains(text(), "Only files in one folder")
                assertContains(reads().last(), "directoryId=league")

                click("Show all folders")
                waitUntil { "directoryId" !in reads().last() }
                assertFalse("directoryId" in reads().last())
                assertFalse("Only files in one folder" in text())
            } finally {
                window.history.replaceState(null, "", original)
            }
        }

    @Test
    fun theSeasonIsOnlyAskedForFilesOfOne() =
        check({ ProblemFolderScreen(DirectoryId("league")) }) {
            root.all("button").first { "Complete Series · 9 of 9 files" in it.textContent.orEmpty() }.click()
            waitUntil { root.all("[aria-label='Choose show: Justice League · Complete Series']").isNotEmpty() }
            click("Choose show: Justice League · Complete Series")
            waitUntil { root.all("dialog").isNotEmpty() }
            click("Search", "dialog")
            waitUntil { "Justice League Unlimited" in text() }
            click("Select Justice League Unlimited (2004)")
            waitUntil { "9 files in" in text() }
            assertEquals(0, root.all("dialog input[type=number]").size)
        }

    @Test
    fun theFolderIsSearchedInsteadOfTheWrongTitle() =
        check(
            { ProblemFolderScreen(DirectoryId("league")) },
            SHOW.copy(
                name = "Alien 3 (1992)",
                mediaKind = MediaKind.MOVIE,
                title = ProblemGroupTitle(MetadataId("hand"), "The Alien Hand 3"),
            ),
        ) {
            click("Choose movie")
            waitUntil { root.all("dialog").isNotEmpty() }
            assertEquals("Alien 3", (root.all("dialog input[type=text]").single() as HTMLInputElement).value)
        }

    @Test
    fun aSeasonIsMatchedWithTheSeasonOfAnotherShow() =
        check({ ProblemFolderScreen(DirectoryId("league")) }) {
            server.results["$PATH/league/match"] = json.encodeToString(ProblemGroupResult(38, skipped = 2))
            root.all("button").first { "Season 3 · 40 of 40 files" in it.textContent.orEmpty() }.click()
            waitUntil { "S03E01.mkv" in text() }
            click("Choose show: Justice League · Season 3")
            waitUntil { root.all("dialog").isNotEmpty() }
            click("Search", "dialog")
            waitUntil { "Justice League Unlimited" in text() }
            click("Select Justice League Unlimited (2004)")
            waitUntil { "40 files in Justice League · Season 3 will be matched with Justice League Unlimited (2004)." in text() }
            assertFalse("POST $PATH/league/match" in server.requests)
            val season = root.all("dialog input[type=number]").single() as HTMLInputElement
            season.value = "1"
            season.dispatchEvent(Event("input", EventInit(bubbles = true)))
            settle()
            click("Change 40 files")
            waitUntil { "Matching 38 files with Justice League Unlimited" in text() }
            assertContains(text(), "2 files skipped")
            val match = json.decodeFromString<ProblemGroupMatchBody>(server.changes.last())
            assertEquals(ProblemGroupMatchBody("wire:tv:2-1", "Season 3/"), match)
            waitUntil { root.all("dialog").isEmpty() }
        }

    @Test
    fun administratorsDownloadFilesButNoDiscs() {
        server.session.writePermissions(setOf(Permission.Global))
        check({ ProblemFolderScreen(DirectoryId("league")) }) {
            val files = listOf("S03E01.mkv" to false, "Extras" to true).map { (name, isDisc) ->
                ProblemFileView(MediaLinkId(name), name, listOf(ProblemCode.NEEDS_EPISODE), isDisc = isDisc)
            }
            server.bodies["$PATH/league/files"] = json.encodeToString(files)
            root.all("button").first { "Season 3 · 40 of 40 files" in it.textContent.orEmpty() }.click()
            waitUntil { "Extras" in text() }
            assertEquals(
                listOf<String?>("Download S03E01.mkv"),
                root.all("button[aria-label^=Download]").map { it.getAttribute("aria-label") },
            )
        }
    }

    @Test
    fun uncertainMatchesAreKeptAfterAQuestion() =
        check({ ProblemFolderScreen(DirectoryId("league")) }) {
            server.results["$PATH/league/keep"] = json.encodeToString(ProblemGroupResult(2))
            click("Keep matches")
            waitUntil { "2 files in Justice League will keep the current title." in text() }
            click("Cancel", "dialog")
            waitUntil { root.all("dialog").isEmpty() }
            assertFalse("POST $PATH/league/keep" in server.requests)

            click("Keep matches")
            waitUntil { root.all("dialog").isNotEmpty() }
            click("Keep matches", "dialog")
            waitUntil { "Kept the matches of 2 files" in text() }
            assertEquals(ProblemGroupBody(), json.decodeFromString<ProblemGroupBody>(server.changes.last()))
        }

    @Test
    fun aFailedRequestKeepsTheQuestionOpen() =
        check({ ProblemFolderScreen(DirectoryId("league")) }) {
            server.refused = setOf("$PATH/league/retry")
            click("Try again")
            waitUntil { "40 files in Justice League will be processed again." in text() }
            click("Try again", "dialog")
            waitUntil { "Couldn't complete the request" in text() }
            assertEquals(1, root.all("dialog").size)
        }
}
