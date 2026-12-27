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
package anystream.presentation.settings.things

import anystream.client.json
import anystream.models.ColonStyle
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
import anystream.models.api.FileNamePreviewBody
import anystream.models.api.FileNamePreviewResponse
import anystream.models.api.LibraryImportFolder
import anystream.models.api.LibraryImportInfo
import anystream.models.api.LibraryImportSettings
import anystream.models.api.LibraryImportsResponse
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormPresenter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString

private const val IMPORTS = "/api/library-imports"
private const val PREVIEW = "$IMPORTS/preview"
private const val MOVIES = "$IMPORTS/movies"

class FileNamesPresenterTest :
    FunSpec({
        val simple = FileNamePatterns(titleFolder = "{Movie Title}", file = "{Movie Title} simple")
        val quality = FileNamePatterns(titleFolder = "{Movie Title}", file = "{Movie Title} quality")

        fun response(settings: LibraryImportSettings?) =
            LibraryImportsResponse(
                libraries = listOf(
                    LibraryImportInfo(
                        libraryId = LibraryId("movies"),
                        name = "Movies",
                        mediaKind = MediaKind.MOVIE,
                        settings = settings,
                        folders = listOf(
                            LibraryImportFolder(DirectoryId("disk1"), "/mnt/disk1"),
                            LibraryImportFolder(DirectoryId("disk2"), "/mnt/disk2"),
                        ),
                    ),
                ),
                presets = listOf(
                    FileNamePresetInfo(FileNamePreset.SIMPLE, MediaKind.MOVIE, simple),
                    FileNamePresetInfo(FileNamePreset.WITH_QUALITY, MediaKind.MOVIE, quality),
                ),
            )

        /** The example is the pattern in capital letters. */
        fun server(settings: LibraryImportSettings? = null) =
            FakeServer().apply {
                answer(IMPORTS, response(settings))
                bodies[MOVIES] = { "" }
                bodies[PREVIEW] = {
                    val file = sent<FileNamePreviewBody>(HttpMethod.Post, PREVIEW).last().patterns.file
                    val examples = listOf(FileNameExample(FileNamePatternField.FILE, file.uppercase()))
                    json.encodeToString(FileNamePreviewResponse(examples))
                }
            }

        fun FakeServer.presenter() = FileNamesPresenter(client(), SettingFormPresenter())

        test("the list says what files are called, or that nothing is added") {
            showThings(server().presenter()) {
                val item = await { it.items != null }.item("movies")
                item.text shouldBe "Not set up, so nothing is added to it"
                item.actions.shouldBeEmpty()
            }
            showThings(server(LibraryImportSettings(quality)).presenter()) {
                val item = await { it.items != null }.item("movies")
                item.text shouldBe "{MOVIE TITLE} QUALITY"
                item.actions.map { it.title } shouldContainExactly listOf("Stop adding downloads")
            }
        }

        test("a library is set up with the first template without choosing anything") {
            val server = server()
            showThings(server.presenter(), openId = "movies") {
                val page = awaitPage()
                page.topics shouldContainExactly listOf("names")
                page.topic("names").onOpen()
                val form = awaitForm { (it.row("preset").control as SettingControl.Choice).examples.size == 2 }
                val choice = form.row("preset").control as SettingControl.Choice
                choice.selected shouldBe "0"
                choice.options.map { it.title } shouldContainExactly listOf("Simple", "With quality", "Custom")
                choice.examples["1"] shouldBe "{MOVIE TITLE} QUALITY"
                form.rows.map { it.id } shouldContainExactly listOf("preset", "folder")
                server.answer(IMPORTS, response(LibraryImportSettings(simple)))
                form.onSave()
                awaitPage { it.form == null && it.actions.isNotEmpty() }.topics shouldContainExactly listOf("names", "folder", "colons")
            }
            val settings = server.sent<LibraryImportSettings>(HttpMethod.Put, MOVIES).single()
            settings.patterns shouldBe simple
            settings.directoryId.shouldBeNull()
        }

        test("a topic keeps the names as they are") {
            val server = server(LibraryImportSettings(quality))
            showThings(server.presenter(), openId = "movies") {
                awaitPage().topic("colons").onOpen()
                enter("colons", "DASH")
                awaitForm().onSave()
                awaitPage { it.form == null }
                awaitPage().topic("folder").onOpen()
                enter("folder", "disk2")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            val (colons, folder) = server.sent<LibraryImportSettings>(HttpMethod.Put, MOVIES)
            colons.patterns.file shouldBe quality.file
            colons.patterns.colonStyle shouldBe ColonStyle.DASH
            folder.directoryId shouldBe DirectoryId("disk2")
        }

        test("own names have an example of the server, which can refuse them") {
            val server = server(LibraryImportSettings(simple))
            val issue = FileNameIssue(FileNamePatternField.FILE, FileNameIssueKind.UNCLOSED_BRACE)
            server.answer(MOVIES, FileNamePreviewResponse(issues = listOf(issue)))
            server.statuses[MOVIES] = HttpStatusCode.BadRequest
            showThings(server.presenter(), openId = "movies", isOneForm = true) {
                enter("preset", "custom")
                enter("pattern.FILE", "{Movie Title} own")
                awaitForm { (it.row("pattern.FILE").control as SettingControl.FileName).example == "{MOVIE TITLE} OWN" }.onSave()
                awaitForm { it.row("pattern.FILE").error != null }.row("pattern.FILE").error shouldBe "A curly bracket is missing."
            }
            server
                .sent<LibraryImportSettings>(HttpMethod.Put, MOVIES)
                .single()
                .patterns.file shouldBe "{Movie Title} own"
        }

        test("without a preview names can still be saved") {
            val server = server(LibraryImportSettings(simple))
            server.bodies.remove(PREVIEW)
            showThings(server.presenter(), openId = "movies", isOneForm = true) {
                awaitPage().text shouldBe simple.file
                enter("preset", "1")
                awaitForm().onSave()
                await { it.open == null }
            }
            server.sent<LibraryImportSettings>(HttpMethod.Put, MOVIES).single().patterns shouldBe quality
        }

        test("adding downloads is stopped after a question") {
            val server = server(LibraryImportSettings(simple))
            showThings(server.presenter(), openId = "movies") {
                awaitPage().actions.run("stop")
                val question = awaitPage { it.question != null }.question
                question?.title shouldBe "Stop adding downloads to Movies?"
                question?.text.orEmpty() shouldNotContain "deleted"
                server.answer(IMPORTS, response(null))
                confirm()
                await { it.open == null && it.items?.single()?.state == ThingState.OFF }
            }
            server.count(HttpMethod.Delete, MOVIES) shouldBe 1
        }
    })
