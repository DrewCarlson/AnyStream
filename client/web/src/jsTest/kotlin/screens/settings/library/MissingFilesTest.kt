/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.screens.settings.library

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.api.MissingFile
import anystream.models.api.MissingFilesResponse
import anystream.models.api.RemoveMissingFilesResponse
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val PATH = "/api/library/movies/missing"

class MissingFilesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun text() = document.body!!.textContent.orEmpty()

    @Test
    fun removedFilesAreGoneWhenTheListDoesNotLoadAgain() =
        runTest {
            val file = MissingFile(MediaLinkId("a"), "/movies/Varnholm.mkv", missingSince = 1)
            server.bodies[PATH] = json.encodeToString(MissingFilesResponse(listOf(file), total = 1, keptDays = 0))
            server.results[PATH] = json.encodeToString(RemoveMissingFilesResponse(removed = 1, kept = 0))
            server.beforeChange = { server.bodies.remove(PATH) }
            var removals = 0
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    MissingFiles(Library(LibraryId("movies"), MediaKind.MOVIE, "Movies"), refreshKey = null, onRemoved = { removals++ })
                }
            }
            waitUntil { root.all(".as-library-missing button").isNotEmpty() }
            root.all(".as-library-missing button").single().click()
            waitUntil { root.all("dialog [type=submit]").isNotEmpty() }
            root.all("dialog [type=submit]").single().click()
            waitUntil { removals == 1 }
            settle(50)
            assertEquals(1, removals)
            assertContains(text(), "Removed 1 file")
            assertFalse("Couldn't remove the missing files" in text())
            assertEquals(0, root.all("dialog, .as-library-missing button").size)
        }
}
