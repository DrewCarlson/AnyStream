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
package anystream.components.settings

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.things.FakeThings
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val FOLDERS = "/api/medialink/libraries/list-files"

class FolderBrowserTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null
    private val saved = mutableListOf<String>()
    private var isClosed = false

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        path: String,
        none: String? = "Next to the media",
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            val row = FakeThings.row("folder", "Folder", SettingControl.Folder(path, none), path) {
                saved += (it as SettingInput.Values).values.single()
            }
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { ValueDialog(row, onClose = { isClosed = true }) }
            }
            waitUntil { root.all(".as-option, .as-error-bar, input").isNotEmpty() }
            block()
        }

    private fun folders(vararg paths: String) {
        server.bodies[FOLDERS] = """{"folders":[${paths.joinToString { "\"$it\"" }}]}"""
    }

    private val names get() = root.all(".as-option").map { it.textContent }
    private val place get() = root.all(".as-folder-path").single().textContent

    private fun button(text: String) = root.all("button").single { it.textContent == text }

    @Test
    fun startsBesideThePresentFolderAndUsesWhatIsOpen(): TestResult {
        folders("/media/movies", "/media/shows")
        return check("/media/movies") {
            assertEquals("/media", place)
            waitUntil { names.size == 3 }
            assertEquals(listOf<String?>("One folder up", "movies", "shows"), names)
            folders()
            button("shows").click()
            waitUntil { "No folders in here" in names }
            assertEquals("/media/shows", place)
            button("Use this folder").click()
            waitUntil { isClosed }
            assertEquals(listOf("/media/shows"), saved)
            assertTrue(isClosed)
        }
    }

    @Test
    fun startsWithTheDrivesWithoutAFolder(): TestResult {
        folders("/", "/media/movies")
        return check("") {
            waitUntil { names.size == 2 }
            assertEquals(listOf<String?>("/", "/media/movies"), names)
            assertTrue(button("Use this folder").hasAttribute("disabled"))
            assertEquals(0, root.all("button").count { it.textContent == "Don't use a folder" })
        }
    }

    @Test
    fun aFolderCanBeTakenAway(): TestResult {
        folders()
        return check("/media") {
            button("Don't use a folder").click()
            assertEquals(listOf(""), saved)
        }
    }

    @Test
    fun aRequiredFolderCannotBeTakenAway(): TestResult {
        folders()
        return check("/media", none = null) {
            assertEquals(0, root.all("button").count { it.textContent == "Don't use a folder" })
        }
    }

    @Test
    fun whatCannotBeReadIsSaid() =
        check("/media/movies") {
            waitUntil { root.all(".as-error-bar").isNotEmpty() }
            assertContains(
                root
                    .all(".as-error-bar")
                    .single()
                    .textContent
                    .orEmpty(),
                "The server can't read this folder.",
            )
            folders("/media/shows")
            button("Try again").click()
            waitUntil { "shows" in names }
            assertContains(names, "shows")
        }

    @Test
    fun whoMayNotLookTypesThePath(): TestResult {
        server.forbidden = setOf(FOLDERS)
        return check("/media/movies") {
            waitUntil { root.all("input").isNotEmpty() }
            val field = root.all("input").single()
            assertEquals("/media/movies", field.asDynamic().value)
            field.enter("/media/shows")
            waitUntil { !button("Use this folder").hasAttribute("disabled") }
            button("Use this folder").click()
            assertEquals(listOf("/media/shows"), saved)
        }
    }

    @Test
    fun findsTheFolderAroundAnother() {
        assertEquals("/media", findParent("/media/movies"))
        assertEquals("/media", findParent("/media/movies/"))
        assertEquals("/", findParent("/media"))
        assertEquals(null, findParent("/"))
        assertEquals("D:\\", findParent("D:\\Movies"))
        assertEquals("D:\\Media", findParent("D:\\Media\\Movies"))
        assertEquals(null, findParent("D:\\"))
    }
}
