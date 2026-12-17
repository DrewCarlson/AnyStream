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
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.Episode
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.api.MediaLookupResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.playerMediaLinkId
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Instant

class TitleEpisodesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val epoch = Instant.fromEpochSeconds(0)
    private val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = epoch)
    private val seasons = (1..2).map { TvSeason(MetadataId("s$it"), "Season $it", "", it, airDate = null, tmdbId = null) }
    private var composition: Composition? = null

    @BeforeTest
    fun addShow() {
        server.bodies["/api/media/show"] = json.encodeToString<MediaLookupResponse>(TvShowResponse(show, seasons))
        addSeason(seasons[0], episodeCount = 14)
        addSeason(seasons[1], episodeCount = 1)
    }

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
    }

    /** Only the first episode has a file. */
    private fun addSeason(
        season: TvSeason,
        episodeCount: Int,
    ) {
        val episodes = (1..episodeCount).map { number ->
            Episode(
                id = MetadataId("${season.id}e$number"),
                showId = show.id,
                seasonId = season.id,
                name = "Part $number",
                tmdbId = number,
                overview = "",
                airDate = null,
                number = number,
                seasonNumber = season.seasonNumber,
                tmdbRating = null,
            )
        }
        val file = MediaLink(
            id = MediaLinkId("file-${season.id}"),
            metadataId = episodes.first().id,
            directoryId = DirectoryId("shows"),
            filePath = "/shows/${season.id}.mkv",
            descriptor = Descriptor.VIDEO,
            mediaKind = MediaKind.TV,
            type = MediaLinkType.LOCAL,
            lifecycleState = "READY",
            createdAt = epoch,
            updatedAt = epoch,
        )
        server.bodies["/api/media/${season.id}"] = json.encodeToString<MediaLookupResponse>(
            SeasonResponse(show, season, episodes, mediaLinkMap = mapOf(episodes.first().id to file)),
        )
    }

    private suspend fun open() {
        val presenter = MediaScreenPresenter(server.client)
        val props = MediaScreenProps(show.id, WatchedChanges(server.client, MainScope()))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) } }
        waitUntil { episodes().isNotEmpty() }
        settle()
    }

    private fun episodes() = root.all("article h3").map { it.textContent }

    @Test
    fun aLongSeasonIsShortAtFirst() =
        runTest {
            open()
            assertEquals(10, episodes().size)
            assertContains(root.textContent!!, "14 episodes · 13 not in your library")
            val button = root.all("button").single { it.textContent == "Show all 14 episodes" }
            button.click()
            waitUntil { episodes().size == 14 }
            assertEquals(14, episodes().size)
            assertEquals("true", button.getAttribute("aria-expanded"))
        }

    @Test
    fun theSeasonIsSwitchedAndPlayedFromItsPicture() =
        runTest {
            open()
            val select = root.querySelector("[aria-label='Season']") as HTMLSelectElement
            assertEquals("s1", select.value)
            select.value = "s2"
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { episodes().size == 1 }
            assertEquals(listOf<String?>("1. Part 1"), episodes())
            assertEquals(1, root.all("[aria-label='Mark Season 2 as watched']").size)
            root.all("[aria-label='Play episode 1: Part 1']").single().click()
            assertEquals(MediaLinkId("file-s2"), playerMediaLinkId.value)
        }

    private suspend fun openMenu(permission: Permission) {
        server.session.writePermissions(setOf(permission))
        open()
        root.all("[aria-label='More']").single().click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
    }

    @Test
    fun whatManagersCanDoIsLastInTheMenu() =
        runTest {
            openMenu(Permission.ManageCollection)
            val entries = root.all("[role=menu] [role]").map { it.textContent.orEmpty() }
            assertEquals(listOf("Edit details", "Change artwork"), entries.drop(entries.lastIndexOf("") + 1).take(2))
        }

    @Test
    fun viewersCannotChangeTheTitle() =
        runTest {
            openMenu(Permission.ViewCollection)
            assertEquals(listOf("Add to playlist", "Share", "Report a problem"), root.all("[role=menuitem]").map { it.textContent })
        }
}
