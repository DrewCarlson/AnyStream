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
import anystream.client.json
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.FileNameExample
import anystream.models.api.FileNameIssue
import anystream.models.api.FileNameIssueKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.models.api.FileNamePreset
import anystream.models.api.FileNamePresetInfo
import anystream.models.api.FileNamePreviewResponse
import anystream.models.api.LibraryFolderCheck
import anystream.models.api.LibraryImportFolder
import anystream.models.api.LibraryImportInfo
import anystream.models.api.LibraryImportSettings
import anystream.models.api.LibraryImportsResponse
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val IMPORTS = "/api/library-imports"

class FileNamesSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null
    private val simple = FileNamePatterns("{Movie Title} ({Release Year})", "{Movie Title} ({Release Year})")
    private val withQuality = FileNamePatterns("{Movie Title} ({Release Year})", "{Movie Title} ({Release Year}) - {Quality Full}")

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun library(
        settings: LibraryImportSettings? = null,
        folders: Int = 1,
        checks: Map<String, List<LibraryFolderCheck>> = emptyMap(),
    ) = LibraryImportInfo(
        libraryId = LibraryId("movies"),
        name = "Movies",
        mediaKind = MediaKind.MOVIE,
        settings = settings,
        folders = List(folders) { LibraryImportFolder(DirectoryId("folder$it"), "/movies$it") },
        checks = checks,
    )

    private fun show(vararg libraries: LibraryImportInfo) {
        val presets = listOf(
            FileNamePresetInfo(FileNamePreset.SIMPLE, MediaKind.MOVIE, simple),
            FileNamePresetInfo(FileNamePreset.WITH_QUALITY, MediaKind.MOVIE, withQuality),
        )
        server.bodies[IMPORTS] = json.encodeToString(LibraryImportsResponse(libraries.toList(), presets))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { FileNamesGroup() } }
    }

    private fun preview(vararg issues: FileNameIssue) {
        val examples = listOf(
            FileNameExample(FileNamePatternField.TITLE_FOLDER, "Varnholm (2019)"),
            FileNameExample(FileNamePatternField.FILE, "Varnholm (2019)/Varnholm (2019).mkv"),
        )
        server.results["$IMPORTS/preview"] =
            json.encodeToString(FileNamePreviewResponse(examples.takeIf { issues.isEmpty() }.orEmpty(), issues.toList()))
    }

    private fun text() = root.textContent.orEmpty()

    private fun button(name: String) = root.all("button").single { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private fun field(label: String) =
        root.all("form label").single { it.textContent.orEmpty().startsWith(label) }.querySelector("textarea") as HTMLTextAreaElement

    private fun saved() = server.requests.count { it == "PUT $IMPORTS/movies" }

    @Test
    fun aLibraryIsSetUpWithATemplate() =
        runTest {
            preview()
            show(library())
            waitUntil { "Not set up" in text() }
            assertContains(text(), "Not set up, so nothing is added to it")
            button("Set up file names of Movies").click()
            waitUntil { ".mkv" in text() }
            // The folder is part of the path of the file already.
            assertEquals(listOf("Varnholm (2019)/Varnholm (2019).mkv"), root.all(".as-file-name-example").map { it.textContent })
            assertEquals("true", button("Simple").getAttribute("aria-pressed"))
            assertFalse("Folder for new titles" in text())

            button("With quality").click()
            waitUntil { field("Movie file").value == withQuality.file }
            button("Save").click()
            waitUntil { saved() == 1 }
            // A preview has the kind of the library as well.
            val sent = server.changes.last { "mediaKind" !in it }
            assertEquals(withQuality, json.decodeFromString<LibraryImportSettings>(sent).patterns)
            waitUntil { root.all("form").isEmpty() }
            assertTrue(root.all("form").isEmpty())
        }

    @Test
    fun aWrongPatternIsExplainedAtItsFieldAndNotSaved() =
        runTest {
            preview()
            show(library(LibraryImportSettings(simple)))
            waitUntil { root.all("ul[aria-label='File names of the libraries'] li").isNotEmpty() }
            button("Edit file names of Movies").click()
            waitUntil { root.all("form").isNotEmpty() }
            preview(FileNameIssue(FileNamePatternField.FILE, FileNameIssueKind.UNKNOWN_TOKEN, "{Titel}"))
            val file = field("Movie file")
            file.value = "{Titel}"
            file.dispatchEvent(Event("input", EventInit(bubbles = true)))
            waitUntil { "doesn't exist" in text() }
            assertEquals("true", field("Movie file").getAttribute("aria-invalid"))
            assertFalse(field("Movie folder").hasAttribute("aria-invalid"))
            assertTrue(button("Save").hasAttribute("disabled"))
            assertEquals(0, saved())
        }

    @Test
    fun whatTheServerRefusesStaysOpenWithTheReason() =
        runTest {
            preview()
            show(library(LibraryImportSettings(simple)))
            waitUntil { root.all("ul[aria-label='File names of the libraries'] li").isNotEmpty() }
            button("Edit file names of Movies").click()
            waitUntil { root.all("form").isNotEmpty() }
            settle()
            val issue = FileNameIssue(FileNamePatternField.TITLE_FOLDER, FileNameIssueKind.NOT_READABLE)
            server.failures["PUT $IMPORTS/movies"] = json.encodeToString(FileNamePreviewResponse(issues = listOf(issue)))
            button("Save").click()
            waitUntil { "couldn't recognize" in text() }
            assertContains(text(), "The library couldn't recognize titles by these names.")
            assertEquals(1, root.all("form").size)
        }

    @Test
    fun aNameThatTheLibraryCannotReadIsMarked() =
        runTest {
            val examples = listOf(true, false).map { FileNameExample(FileNamePatternField.FILE, "Varnholm $it.mkv", isReadable = it) }
            server.results["$IMPORTS/preview"] = json.encodeToString(FileNamePreviewResponse(examples))
            show(library())
            waitUntil { "Not set up" in text() }
            button("Set up file names of Movies").click()
            waitUntil { "Varnholm false.mkv" in text() }
            assertEquals(1, root.all(".as-file-name-examples [role=alert]").size)
            assertContains(text(), "The library couldn't recognize this name.")
        }

    @Test
    fun aPlaceholderIsInsertedWhereSomethingWasSelected() =
        runTest {
            preview()
            show(library())
            waitUntil { "Not set up" in text() }
            button("Set up file names of Movies").click()
            waitUntil { root.all("form").isNotEmpty() }
            val file = field("Movie file")
            file.focus()
            file.setSelectionRange(0, "{Movie Title}".length)
            file.dispatchEvent(Event("blur"))
            button("Placeholders").click()
            waitUntil { "{Movie CleanTitle}" in text() }
            button("Insert {Movie CleanTitle}").click()
            waitUntil { field("Movie file").value.startsWith("{Movie CleanTitle}") }
            assertEquals("{Movie CleanTitle} ({Release Year})", field("Movie file").value)
            assertEquals(simple.titleFolder, field("Movie folder").value)
        }

    @Test
    fun severalFoldersAreAChoice() =
        runTest {
            preview()
            show(library(folders = 2))
            waitUntil { "Not set up" in text() }
            button("Set up file names of Movies").click()
            waitUntil { "Folder for new titles" in text() }
            assertContains(text(), "/movies1")
        }

    @Test
    fun aFolderThatNothingCanBeWrittenToIsAProblem() =
        runTest {
            preview()
            val check = LibraryFolderCheck(LibraryId("movies"), DirectoryId("folder0"), "/movies0", problem = "The folder is read-only")
            show(library(LibraryImportSettings(simple), checks = mapOf("Home" to listOf(check))))
            waitUntil { root.all(".as-setting-problem").isNotEmpty() }
            assertEquals("/movies0: The folder is read-only", root.all(".as-setting-problem").single().textContent)
        }

    @Test
    fun withoutALibraryForItNothingIsShown() =
        runTest {
            show()
            waitUntil { "GET $IMPORTS" in server.requests }
            settle()
            assertEquals("", root.all(".as-settings-group").joinToString { it.textContent.orEmpty() })
        }
}
