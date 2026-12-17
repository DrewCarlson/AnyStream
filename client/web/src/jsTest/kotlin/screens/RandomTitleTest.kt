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
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TvShow
import anystream.models.api.RandomTitle
import anystream.models.api.TvShowsResponse
import anystream.playerMediaLinkId
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class RandomTitleTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
    }

    @Test
    fun aRandomTitleOfTheLibraryIsPlayedOrTheReasonIsShown() =
        runTest {
            val library = Library(LibraryId("random"), MediaKind.TV, "TV")
            val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
            server.bodies["/api/library"] = json.encodeToString(listOf(library))
            server.bodies["/api/library/random"] = json.encodeToString(TvShowsResponse(listOf(show), emptyList(), total = 1))
            server.bodies["/api/library/random/filters"] = json.encodeToString(LibraryFilters())
            server.bodies["/api/home/random"] = json.encodeToString(RandomTitle())
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { LibraryScreen(library.id) } }

            fun button() = root.querySelector("[aria-label='Play a random title']") as? HTMLElement
            waitUntil { button() != null }
            button()!!.click()
            val message = "There is nothing here that you haven't watched."
            waitUntil { message in root.textContent.orEmpty() }
            assertTrue(message in root.textContent.orEmpty())

            server.bodies["/api/home/random"] = json.encodeToString(RandomTitle(MetadataId("a"), MediaLinkId("file"), "a"))
            button()!!.click()
            waitUntil { playerMediaLinkId.value != null }
            assertEquals(MediaLinkId("file"), playerMediaLinkId.value)
        }
}
