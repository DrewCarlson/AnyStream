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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitlePosition
import anystream.client.SubtitleSize
import anystream.client.SubtitleStyle
import anystream.screens.settings.CurrentSubtitleStyle
import anystream.settle
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitlePreviewTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    @Test
    fun theExampleLooksLikeWhatIsChosen() =
        runTest {
            var changes by mutableStateOf(0)
            val style = SubtitleStyle(SubtitleSize.LARGE, SubtitleColor.YELLOW, SubtitleBackground.BLACK, SubtitlePosition.HIGH)
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    Text("$changes")
                    CurrentSubtitleStyle()
                }
            }
            settle()
            server.client.playbackPreferences.subtitles.style = style
            changes++
            settle()
            val text = root.all("span").first { it.textContent == "subtitles" }
            assertEquals("rgb(255, 233, 74)", window.getComputedStyle(text).color)
            assertEquals("rgb(0, 0, 0)", window.getComputedStyle(text.parentElement!!).backgroundColor)
        }
}
