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
package anystream.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.all
import anystream.settle
import anystream.util.BrowserTitle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PageNavigationTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var path by mutableStateOf("/home")
    private var title by mutableStateOf<String?>("Home")
    private var composition: Composition? = null
    private val focused get() = document.activeElement?.textContent

    private fun render(page: @Composable () -> Unit = {}) {
        composition = renderComposable(root) {
            SkipLink()
            Div({ id(PAGE_CONTENT) }) {
                PageHeadingEffects(path)
                title?.let { H1 { Text(it) } }
                page()
            }
        }
    }

    @AfterTest
    fun cleanUp() {
        BrowserTitle.playing = null
        composition?.dispose()
        root.remove()
    }

    @Test
    fun theHeadingIsTheTitleOfTheTabUntilSomethingPlays() =
        runTest {
            render()
            assertEquals("Home · AnyStream", document.title)
            title = "Movies"
            waitUntil { document.title == "Movies · AnyStream" }
            assertEquals("Movies · AnyStream", document.title)
            BrowserTitle.playing = "Song · Artist"
            title = "Series"
            settle()
            assertEquals("Song · Artist · AnyStream", document.title)
            BrowserTitle.playing = null
            assertEquals("Series · AnyStream", document.title)
            title = null
            waitUntil { document.title == "AnyStream" }
            assertEquals("AnyStream", document.title)
        }

    @Test
    fun aNewPageGetsTheFocusOnceItIsLoaded() =
        runTest {
            render()
            settle()
            assertNotEquals("Home", focused)

            title = null
            path = "/media/movie"
            settle()
            title = "Movie"
            waitUntil { focused == "Movie" }
            assertEquals("Movie", focused)
        }

    @Test
    fun aFieldOfTheNewPageKeepsTheFocus() =
        runTest {
            render { Input(InputType.Text) }
            path = "/search"
            val field = root.all("input").single()
            field.focus()
            settle()
            assertEquals<Any?>(field, document.activeElement)
        }

    @Test
    fun choosingAPageOfTheSettingsKeepsTheFocusInTheirMenu() =
        runTest {
            title = "Account"
            path = "/settings/account"
            composition = renderComposable(root) {
                Div({ classes("as-settings-menu") }) { Button { Text("Playback") } }
                Div({ id(PAGE_CONTENT) }) {
                    PageHeadingEffects(path)
                    title?.let { H1 { Text(it) } }
                }
            }
            root.all("button").single().focus()
            title = "Playback"
            path = "/settings/playback"
            settle()
            assertEquals("Playback · AnyStream", document.title)
            assertEquals<Any?>(root.all("button").single(), document.activeElement)
        }

    @Test
    fun aSettingThatALinkLeadsToKeepsTheFocus() =
        runTest {
            render { Div({ classes("as-settings-view") }) { Button { Text("Search sites") } } }
            title = "Downloads"
            path = "/settings/downloads"
            val setting = root.all(".as-settings-view button").single()
            setting.focus()
            settle()
            assertEquals<Any?>(setting, document.activeElement)
        }

    @Test
    fun theMenuCanBeSkipped() =
        runTest {
            render()
            val link = root.all(".as-skip-link").single()
            link.focus()
            link.click()
            assertEquals("Home", (document.activeElement as HTMLElement).textContent)
        }
}
