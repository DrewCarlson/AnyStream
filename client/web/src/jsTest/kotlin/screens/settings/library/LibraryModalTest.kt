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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.components.LocalToaster
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.api.SettingView
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryModalTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private val titles get() = root.all("dialog").map { it.getAttribute("aria-label") }

    private fun button(name: String) = root.all("button").last { it.textContent == name || it.getAttribute("aria-label") == name }

    /** What the browser sends for Escape, to the dialog in front. */
    private fun escape() {
        root.all("dialog").last().dispatchEvent(Event("cancel"))
    }

    @Test
    fun closesWithItsButtonAndOneAfterTheOtherWithEscape() =
        runTest {
            var isOpen by mutableStateOf(false)
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    Button({ onClick { isOpen = true } }) { Text("Open") }
                    if (isOpen) EditLibraryModal(Library(LibraryId("movies"), MediaKind.MOVIE, "Movies"), onClosed = { isOpen = false })
                }
            }
            val opener = button("Open")
            opener.focus()
            opener.click()
            waitUntil { titles.isNotEmpty() }
            settle()
            assertTrue(root.all("dialog").single().contains(document.activeElement))

            button("Add folder").click()
            waitUntil { titles.size == 2 }
            settle()
            assertEquals(listOf<String?>("Movies", "Add folder to Movies"), titles)
            assertTrue(root.all("dialog").last().contains(document.activeElement))
            escape()
            settle()
            assertEquals(listOf<String?>("Movies"), titles)
            escape()
            settle()
            assertEquals(emptyList(), titles)
            assertEquals<Any?>(opener, document.activeElement)

            opener.click()
            waitUntil { titles.isNotEmpty() }
            settle()
            button("Close").click()
            settle()
            assertEquals(emptyList(), titles)
            assertEquals<Any?>(opener, document.activeElement)
        }

    @Test
    fun foldersThatCouldNotBeLoadedAreNotMissing() =
        runTest {
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    EditLibraryModal(Library(LibraryId("movies"), MediaKind.MOVIE, "Movies"), onClosed = {})
                }
            }
            waitUntil { root.all(".as-error-bar").isNotEmpty() }
            assertTrue("No folders yet" !in root.textContent.orEmpty())
            server.bodies["/api/library/movies/directories"] = "[]"
            button("Try again").click()
            waitUntil { "No folders yet" in root.textContent.orEmpty() }
            assertTrue("No folders yet" in root.textContent.orEmpty())
            assertEquals(emptyList(), root.all(".as-error-bar"))
        }

    @Test
    fun foldersAreOpenedAndChosenWithButtons() =
        runTest {
            val chosen = mutableListOf<String>()
            server.bodies["/api/medialink/libraries/list-files"] = """{"folders":["/media","/old"]}"""
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    LibraryFolderPicker(excluded = listOf("/old"), onCancel = {}, onSelect = chosen::add)
                }
            }
            waitUntil { root.all(".as-folder-row").size == 2 }
            assertEquals(1, root.all(".as-folder-row button:disabled").size)
            assertTrue(button("Add this folder").hasAttribute("disabled"))
            server.bodies["/api/medialink/libraries/list-files"] = """{"folders":["/media/movies"]}"""
            root.all("[aria-label='Open media']").single().click()
            settle()
            assertEquals(listOf<String?>("root", "media"), root.all(".as-breadcrumb").map { it.textContent })
            waitUntil { document.activeElement == root.all(".as-folder-picker-list").singleOrNull() }
            button("Add this folder").click()
            assertEquals(listOf("/media"), chosen)
        }

    @Test
    fun messagesAreShownInTheDialogInFront() =
        runTest {
            var isOpen by mutableStateOf(true)
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    val toaster = LocalToaster.current
                    if (isOpen) {
                        LibraryModal("Library", onClose = { isOpen = false }) {
                            Button({ onClick { toaster.show("Scan started") } }) { Text("Scan") }
                        }
                    }
                }
            }
            waitUntil { titles.isNotEmpty() }
            button("Scan").click()
            waitUntil { root.all(".as-toast").isNotEmpty() }
            assertEquals(1, root.all(".as-toast").size)
            assertEquals(1, root.all("dialog .as-toast").size)

            escape()
            settle()
            assertEquals(1, root.all(".as-toast").size)
        }

    private fun setting(
        key: String,
        isOn: Boolean,
    ) {
        val setting = SettingView(key, isOn.toString(), "bool", "basic", "libraries", key, "", "false", null, 0)
        server.bodies["/api/settings/$key"] = Json.encodeToString(setting)
        server.results["/api/settings/$key"] = Json.encodeToString(setting)
    }

    private fun showBooks() {
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) {
                EditLibraryModal(Library(LibraryId("books"), MediaKind.BOOK, "Books"), onClosed = {})
            }
        }
    }

    private val switches get() = root.all("input[role=switch]").map { it as HTMLInputElement }

    @Test
    fun theFirstFolderTurnsOnLookingUpDetailsUnlessTheUserDoesNotWantThat() =
        runTest {
            server.session.writePermissions(setOf(Permission.Global))
            setting("books.look_up_details", isOn = false)
            setting("books.use_metadata_service", isOn = false)
            server.bodies["/api/library/books/directories"] = "[]"
            server.bodies["/api/medialink/libraries/list-files"] = """{"folders":["/media"]}"""
            showBooks()
            waitUntil { "No folders yet" in root.textContent.orEmpty() && switches.any { !it.disabled } }
            assertEquals(listOf(false), switches.map { it.checked })

            button("Add folder").click()
            waitUntil { root.all(".as-folder-row").isNotEmpty() }
            assertEquals(true, switches.last().checked)
            server.bodies["/api/medialink/libraries/list-files"] = """{"folders":["/media/books"]}"""
            root.all("[aria-label='Open media']").single().click()
            waitUntil { !button("Add this folder").hasAttribute("disabled") }
            button("Add this folder").click()
            val expected = listOf(
                "PUT /api/settings/books.use_metadata_service",
                "PUT /api/settings/books.look_up_details",
                "PUT /api/library/books",
            )
            waitUntil { expected.last() in server.requests }
            assertEquals(expected, server.requests.filter { it.startsWith("PUT") })
        }

    @Test
    fun lookingUpDetailsIsAnOptionOfTheLibrary() =
        runTest {
            server.session.writePermissions(setOf(Permission.Global))
            setting("books.look_up_details", isOn = true)
            setting("books.use_metadata_service", isOn = false)
            server.bodies["/api/library/books/directories"] = "[]"
            showBooks()
            waitUntil { switches.any { it.checked } }
            assertTrue("from Open Library, which receives" in root.textContent.orEmpty())
            switches.single().click()
            waitUntil { server.changes.isNotEmpty() && !switches.single().checked }
            assertEquals(listOf("""{"value":"false"}"""), server.changes)
            assertEquals(false, switches.single().checked)
        }

    @Test
    fun onlyThoseWhoConfigureTheServerCanLookUpDetails() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageCollection))
            server.bodies["/api/library/books/directories"] = "[]"
            showBooks()
            waitUntil { "No folders yet" in root.textContent.orEmpty() }
            assertEquals(emptyList(), switches)
        }

    @Test
    fun nfoFilesAreOnlyWrittenWhenItIsTurnedOn() =
        runTest {
            val path = "/api/library/movies/nfo"
            server.bodies[path] = """{"writesFiles":false}"""
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    EditLibraryModal(Library(LibraryId("movies"), MediaKind.MOVIE, "Movies"), onClosed = {})
                }
            }

            fun toggle() = root.all("input[role=switch]").single() as HTMLInputElement
            waitUntil { root.all("input[role=switch]").isNotEmpty() && !toggle().disabled }
            assertEquals(false, toggle().checked)
            toggle().click()
            waitUntil { server.changes.isNotEmpty() && toggle().checked && !toggle().disabled }
            assertEquals(true, toggle().checked)
            assertEquals(listOf("""{"writesFiles":true}"""), server.changes)

            server.refused = setOf(path)
            toggle().click()
            waitUntil { root.all(".as-toast").isNotEmpty() }
            settle()
            assertEquals(true, toggle().checked)
        }
}
