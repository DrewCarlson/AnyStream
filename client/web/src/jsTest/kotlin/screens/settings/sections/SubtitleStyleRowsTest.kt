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
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitlePosition
import anystream.client.SubtitleSize
import anystream.client.SubtitleStyle
import anystream.settle
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitleStyleRowsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private suspend fun choose(
        row: String,
        option: Int,
    ) {
        val label = root.all("label").first { it.textContent.orEmpty().startsWith(row) }
        val select = label.querySelector("select") as HTMLSelectElement
        select.value = option.toString()
        select.dispatchEvent(Event("change", js("({ bubbles: true })")))
        settle()
    }

    @Test
    fun theExampleLooksLikeWhatIsChosen() =
        runTest {
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { SubtitleStyleRows() } }
            settle()
            choose("Size", SubtitleSize.LARGE.ordinal)
            choose("Color", SubtitleColor.YELLOW.ordinal)
            choose("Background", SubtitleBackground.BLACK.ordinal)
            choose("Position", SubtitlePosition.HIGH.ordinal)
            assertEquals(
                SubtitleStyle(SubtitleSize.LARGE, SubtitleColor.YELLOW, SubtitleBackground.BLACK, SubtitlePosition.HIGH),
                server.client.playbackPreferences.subtitles.style,
            )
            val text = root.all("span").first { it.textContent == "subtitles" }
            assertEquals("rgb(255, 233, 74)", window.getComputedStyle(text).color)
            assertEquals("rgb(0, 0, 0)", window.getComputedStyle(text.parentElement!!).backgroundColor)
        }
}
