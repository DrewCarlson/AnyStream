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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composition
import anystream.all
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleService
import anystream.presentation.account.ScrobblingModel
import kotlinx.browser.document
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class ScrobblingGroupTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(model: ScrobblingModel) {
        composition = renderComposable(root) { ScrobblingGroup(model) }
    }

    @Test
    fun nothingIsShownWithoutServices() {
        show(ScrobblingModel())
        assertEquals("", root.textContent)
    }

    @Test
    fun eachServiceHasTheActionThatFits() {
        var chosen: ScrobbleService? = null
        show(
            ScrobblingModel(
                connections = listOf(
                    ScrobbleConnection(ScrobbleService.TRAKT, "lea"),
                    ScrobbleConnection(ScrobbleService.LASTFM, "lea", problem = "It ended.", isRejected = true),
                    ScrobbleConnection(ScrobbleService.LISTENBRAINZ),
                ),
                onConnect = { chosen = it },
            ),
        )
        val labels = root.all("button").map { it.getAttribute("aria-label") }
        assertEquals(
            listOf("Disconnect Trakt", "Connect again Last.fm", "Disconnect Last.fm", "Connect ListenBrainz"),
            labels,
        )
        root.all("button").last().click()
        assertEquals(ScrobbleService.LISTENBRAINZ, chosen)
    }

    @Test
    fun theCodeAndThePageAreShownWhileTheUserConnects() {
        show(
            ScrobblingModel(
                connections = listOf(ScrobbleConnection(ScrobbleService.TRAKT)),
                connecting = ScrobbleService.TRAKT,
                login = ScrobbleLogin("1", "https://trakt.tv/activate", "ABCD", intervalSeconds = 5),
            ),
        )
        assertContains(root.textContent.orEmpty(), "ABCD")
        assertEquals("https://trakt.tv/activate", root.all("a").single().getAttribute("href"))
    }
}
