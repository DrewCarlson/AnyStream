/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import anystream.FakeApp
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobooksResponse
import anystream.music.LocalMusicPlayer
import anystream.music.MusicPlayer
import anystream.presentation.audiobook.AudiobookSelection
import anystream.settle
import anystream.state.rememberWatchStates
import anystream.util.audiobookAddress
import anystream.waitUntil
import app.softwork.routingcompose.Path
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class AudiobookScreensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val player = MusicPlayer(server.client)
    private var composition: Composition? = null
    private val libraryId = LibraryId("listened-books")
    private val address = mutableStateOf("/library/$libraryId")
    private val router = object : Router {
        override val currentPath get() = Path(address.value, null)

        override fun navigate(
            to: String,
            hide: Boolean,
            replace: Boolean,
        ) {
            address.value = to
        }

        @Composable
        override fun getPath(initPath: String) = address
    }
    private val books = listOf("First" to 1990, "Second" to 2010).map { (title, year) ->
        Audiobook(MetadataId(title), title, duration = 60.minutes, addedAt = Instant.fromEpochSeconds(0), year = year)
    }

    @AfterTest
    fun cleanUp() {
        player.stop()
        composition?.dispose()
        root.remove()
    }

    private fun render(content: @Composable () -> Unit) {
        composition = renderComposable(root) {
            FakeApp(server.client, router) { CompositionLocalProvider(LocalMusicPlayer provides player, content) }
        }
    }

    private suspend fun openMenu(title: String): List<HTMLElement> {
        waitUntil { root.all("[aria-label='More options for $title']").isNotEmpty() }
        root.all("[aria-label='More options for $title']").single().click()
        settle()
        return root.all("[role=menuitem]")
    }

    @Test
    fun aFilterEndsTheSelection() =
        runTest {
            server.bodies["/api/audiobooks/library/$libraryId"] = json.encodeToString(AudiobooksResponse(books))
            render { AudiobookLibraryScreen(Library(libraryId, MediaKind.AUDIOBOOK, "Audiobooks")) }
            openMenu("First").single { it.textContent == "Select" }.click()
            settle()
            assertEquals("1 selected", root.querySelector(".as-selection-count")?.textContent)
            address.value = audiobookAddress(libraryId, AudiobookSelection(query = LibraryQuery(decade = 2010)))
            settle()
            assertEquals(1, root.all(".as-selectable").size)
            assertEquals(null, root.querySelector(".as-selection-count")?.textContent)
        }

    @Test
    fun theBookInThePlayerHasNoMarks() =
        runTest {
            player.playBook(AudiobookResponse(books.first(), listOf(AudiobookPart(MediaLinkId("file"), ZERO, 60.minutes))))
            val items = mutableMapOf<String, List<String>>()
            render {
                val states = rememberWatchStates(books.associate { it.id to UserMediaState() }, load = Unit, onChanged = {})
                books.forEach { book -> items[book.title] = states.audiobookMenu(book.id, book.title).map { it.toString() } }
            }
            settle()
            assertEquals(listOf(0, 1), books.map { items[it.title]?.size })
        }
}
