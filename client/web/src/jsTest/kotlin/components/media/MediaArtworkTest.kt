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
package anystream.components.media

import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLImageElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val PIXEL = "R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw=="
private const val EARLIER = "data:image/gif;base64,$PIXEL"
private const val STORED = "data:image/gif;charset=stored;base64,$PIXEL"
private const val MISSING = "data:image/gif;base64,missing"

class MediaArtworkTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null
    private var url by mutableStateOf<String?>(null)

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(earlierUrl: String?) {
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) { Artwork(url, "poster", "Dune", earlierUrl) }
        }
    }

    private fun find(address: String): HTMLElement? = root.all("img").find { it.getAttribute("src") == address }

    @Test
    fun thePictureOfTheProviderStaysUntilTheServerHasItsOwn() =
        runTest {
            show(EARLIER)
            waitUntil { (find(EARLIER) as? HTMLImageElement)?.complete == true }
            val earlier = find(EARLIER)
            assertEquals("no-referrer", earlier?.getAttribute("referrerpolicy"))
            url = MISSING
            waitUntil { find(MISSING) != null }
            settle(500)
            // The same element, so nothing flashes.
            assertEquals(earlier, find(EARLIER))
            assertTrue(root.all(".as-media-artwork-fallback").isEmpty())

            url = STORED
            waitUntil { find(STORED)?.classList?.contains("is-loading") == false }
            assertEquals(earlier, find(EARLIER))
            waitUntil { find(EARLIER) == null }
            assertEquals(1, root.all("img").size)
        }

    @Test
    fun aMissingPictureIsAskedForAgain() =
        runTest {
            url = MISSING
            show(null)
            waitUntil { root.all(".as-media-artwork-fallback").isNotEmpty() }
            assertEquals(1, root.all(".as-media-artwork-fallback").size)
            val first = find(MISSING)
            settle(2500)
            assertNotEquals(first, find(MISSING))
            assertEquals(1, root.all("img").size)
        }
}
