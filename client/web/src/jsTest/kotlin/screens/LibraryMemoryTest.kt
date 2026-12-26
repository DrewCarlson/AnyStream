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
import androidx.compose.runtime.mutableStateOf
import anystream.FakeApp
import anystream.FakeServer
import anystream.all
import anystream.client.LibrarySelection
import anystream.client.json
import anystream.components.WithLetters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.settle
import anystream.state.LibraryPage
import anystream.state.LibraryTitles
import anystream.state.keepSelection
import anystream.state.rememberLibraryAddress
import anystream.waitUntil
import app.softwork.routingcompose.Path
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryMemoryTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val movies = LibraryId("movies")
    private val address = mutableStateOf("/library/movies")
    private var composition: Composition? = null

    private val router = object : Router {
        override val currentPath get() = Path("/", null)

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

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun render(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    @Test
    fun theLastChoiceIsRestoredUnlessTheAddressHasOne() =
        runTest {
            server.client.keepSelection(movies, LibrarySelection(LibraryQuery(LibrarySort.RATING)))
            render { Text(rememberLibraryAddress(movies)) }
            settle()
            assertEquals("/library/movies?sort=rating", root.textContent)
            assertEquals("/library/movies?sort=rating", address.value)

            address.value = "/library/movies?genre=drama"
            settle()
            assertEquals("/library/movies?genre=drama", root.textContent)

            // The way to another screen isn't turned around.
            address.value = "/media/a"
            settle()
            assertEquals("/media/a", address.value)
        }

    @Test
    fun theListOfArtistsIsRestored() =
        runTest {
            server.client.keepSelection(movies, LibrarySelection(showsGroups = true))
            render { Text(rememberLibraryAddress(movies, groupsView = "artists")) }
            settle()
            assertEquals("/library/movies?view=artists", address.value)
        }

    @Test
    fun aLetterLeadsToItsPlace() =
        runTest {
            server.bodies["/api/library/movies/letters"] = json.encodeToString(mapOf("A" to 0, "T" to 70))
            val titles = LibraryTitles { offset, limit -> LibraryPage(List(limit) { "title" }, offset, total = 100) }
            titles.refresh()
            render { WithLetters(movies, LibraryQuery(), titles) {} }
            // There is room for them before they are known.
            assertEquals(1, root.all(".as-letters").size)
            waitUntil { root.all(".as-letters button").isNotEmpty() }
            assertEquals(listOf("A", "T"), root.all(".as-letters button").map { it.textContent })
            root.all(".as-letters button").last().click()
            assertEquals(70, titles.jumpTarget)
            assertTrue("GET /api/library/movies/letters" in server.requests)
        }
}
