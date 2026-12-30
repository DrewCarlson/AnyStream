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
import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.api.EpisodeOption
import anystream.models.api.EpisodeOptionSeason
import anystream.models.api.EpisodeOptionShow
import anystream.models.api.EpisodeOptions
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemMatchRequest
import anystream.models.api.ItemProblemView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.MatchedEpisodes
import anystream.screens.admin.ItemDrillIn
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLInputElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Instant

private const val PATH = "/api/activity/items/file"

class EpisodePickerTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun episode(
        number: Int,
        title: String,
        overview: String,
    ) = EpisodeOption(
        remoteId = "wire:tv:1-11-$number",
        seasonNumber = 11,
        number = number,
        title = title,
        airDate = Instant.parse("2015-07-17T00:00:00Z"),
        overview = overview,
        metadataId = MetadataId("e$number"),
    )

    private fun text() = document.body!!.textContent.orEmpty()

    private fun click(label: String) = root.all("button").first { it.textContent == label }.click()

    @Test
    fun theEpisodeOfAFileIsChosen() =
        runTest {
            val wrong = episode(18, "Keegan-Michael Key 5", "Keegan-Michael Key returns.")
            val right = episode(17, "Keegan-Michael Key 4", "The cast meets Keegan-Michael Key again.")
            val item = ItemSummaryView(
                mediaLinkId = MediaLinkId("file"),
                libraryId = LibraryId("tv"),
                libraryName = "TV shows",
                filePath = "/tv/Whose Line/Whose Line - S11E18 - Keegan-Michael Key 4.mkv",
                lifecycleState = LifecycleState.READY,
                lifecycleUpdatedAt = 1,
                metadataId = MetadataId("e18"),
                metadataTitle = wrong.title,
                verbState = ItemVerbState.HEALTHY,
                problems = listOf(
                    ItemProblemView(
                        id = 1,
                        mediaLinkId = MediaLinkId("file"),
                        stage = Stage.IDENTIFY,
                        target = "",
                        code = ProblemCode.UNCERTAIN_MATCH,
                        message = null,
                        retryAt = null,
                        firstAt = 1,
                        lastAt = 1,
                        cause = RunCause.SYSTEM,
                        runId = null,
                    ),
                ),
            )
            server.bodies[PATH] = json.encodeToString(
                ItemDetailView(item, match = MatchedEpisodes("Whose Line Is It Anyway?", listOf(wrong)), mediaKind = MediaKind.TV),
            )
            server.bodies["$PATH/episodes"] = json.encodeToString(
                EpisodeOptions(
                    fileName = "Whose Line - S11E18 - Keegan-Michael Key 4.mkv",
                    showName = "Whose Line",
                    show = EpisodeOptionShow("wire:tv:1", "Whose Line Is It Anyway?", 1998),
                    seasons = listOf(
                        EpisodeOptionSeason(11, "Blood War", listOf(right, wrong)),
                        EpisodeOptionSeason(0, "Specials", listOf(right.copy(remoteId = "wire:tv:1-0-1", seasonNumber = 0))),
                    ),
                    currentIds = listOf(wrong.remoteId),
                    suggestedIds = listOf(right.remoteId),
                ),
            )
            server.bodies["$PATH/matches"] = json.encodeToString(
                listOf(ItemMatchCandidate("wire:tv:2", "Whose Line UK", 1988, mediaKind = MediaKind.TV)),
            )
            server.results["$PATH/match"] = json.encodeToString<CommandAcceptance>(CommandAcceptance.Accepted(JobId(1)))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { ItemDrillIn(MediaLinkId("file")) } }
            waitUntil { "S11 E18 · Keegan-Michael Key 5" in text() }
            assertContains(text(), "Whose Line Is It Anyway? · Jul 17, 2015")

            click("Choose episode")
            waitUntil { "Suggested" in text() }
            assertContains(text(), "Keep this match")
            val seasons = root.all("dialog [aria-label='Season'] option").map { it.textContent }
            assertEquals(listOf<String?>("Season 11 · Blood War", "Specials"), seasons)
            click("Choose another show")
            waitUntil { "Whose Line UK" in text() }
            assertEquals("INPUT", document.activeElement?.tagName)
            click("Back")
            waitUntil { "Suggested" in text() }
            settle()
            assertEquals("Choose episode", document.activeElement?.textContent)

            server.refused = setOf("$PATH/match")
            root.all(".as-form-footer button").first { it.textContent == "Keep this match" }.click()
            waitUntil { root.all(".as-form-footer .as-dialog-error").isNotEmpty() }
            assertEquals("Couldn't change the match. Try again.", root.all(".as-dialog-error").single().textContent)
            server.refused = emptySet()

            val option = root
                .all(
                    "input[type=radio]",
                ).first { it.getAttribute("aria-label") == "S11 E17 Keegan-Michael Key 4, Jul 17, 2015" }
            (option as HTMLInputElement).click()
            settle()
            assertEquals("S11 E17 · Keegan-Michael Key 4", root.all(".as-picker-chosen").single().textContent)
            root.all(".as-form-footer button").first { it.textContent == "Choose episode" }.click()
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals(
                ItemMatchRequest("wire:tv:1", listOf(right.remoteId)),
                json.decodeFromString<ItemMatchRequest>(server.changes.last()),
            )
        }
}
