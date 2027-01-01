/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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

import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.LiveTvScreen
import anystream.all
import anystream.client.json
import anystream.models.api.ChannelEditor
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvGuide
import anystream.models.api.TvRow
import anystream.presentation.livetv.LiveTvScreenModel
import anystream.presentation.livetv.Television
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val HOUR = 3_600_000L
private const val NOW = 400_000 * HOUR

class LiveTvScreenTest {
    private val root = (document.createElement("div") as HTMLElement).also { document.body?.appendChild(it) }
    private val scope: CoroutineScope = MainScope()
    private val server = FakeServer()
    private val television = Television(server.client.liveTv, scope, onPlay = {}, onOpenTitle = {})

    init {
        val film = TvAiring("film", "1", NOW, NOW + HOUR, "Film", actions = setOf("watch"))
        val channel = TvChannel("1", "Cinema", number = "8", actions = setOf("watch"))
        server.bodies["/api/live-tv/guide"] = json.encodeToString(TvGuide(NOW, listOf(TvRow(channel, listOf(film))), canManage = true))
        server.bodies["/api/live-tv/editor"] = json.encodeToString(ChannelEditor(emptyList(), emptyList(), emptyMap(), "UTC"))
    }

    private val composition = renderComposable(root) {
        FakeApp(server.client, FakeRouter("/live-tv")) { LiveTvScreen(LiveTvScreenModel(television)) }
    }

    @AfterTest
    fun cleanUp() {
        composition.dispose()
        scope.cancel()
        root.remove()
    }

    private fun text() = root.textContent.orEmpty()

    @Test
    fun aFailedActionIsToldInTheDialog() =
        runTest {
            waitUntil { root.all(".as-tv-program").isNotEmpty() }
            val program = root.all(".as-tv-program").first()
            assertContains(program.getAttribute("aria-label").orEmpty(), "on now")
            program.click()
            waitUntil { root.all("dialog").isNotEmpty() }
            server.failures["POST /api/live-tv/tune"] = "Broken"
            root.all("dialog .as-btn-primary").single().click()
            waitUntil { root.all("dialog [role=alert]").isNotEmpty() }
            assertContains(
                root
                    .all("dialog [role=alert]")
                    .single()
                    .textContent
                    .orEmpty(),
                "Couldn't play",
            )
        }

    @Test
    fun theEditorAsksBeforeAChannelIsLost() =
        runTest {
            waitUntil { television.isLoaded }
            television.openEditor()
            waitUntil { "New channel" in text() }
            root.all(".as-tv-editor .as-btn-primary").first().click()

            fun movies() = root.all(".as-tv-editor button").firstOrNull { it.textContent == "Movies" }

            waitUntil { movies() != null }
            movies()?.click()
            waitUntil { television.hasUnsavedChanges }
            television.goBack()
            waitUntil { "Discard your changes?" in text() }
            assertTrue(television.isEditing)
            assertEquals("Keep editing", root.all("dialog .as-btn-secondary").single().textContent)
        }
}
