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

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.RejectionReason
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.LibraryFoldersView
import anystream.models.api.LibraryNfoOptions
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingGroup
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages
import anystream.models.api.SettingSection
import anystream.models.api.SettingValue
import anystream.models.api.SettingValues
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingFormPresenter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod

private const val FOLDERS = "/api/activity/folders"
private const val DISK_1 = "/api/library/directory/disk1"

class LibrariesPresenterTest :
    FunSpec({
        fun folder(
            id: String,
            files: Int,
        ) = FolderView(
            directoryId = DirectoryId(id),
            libraryId = LibraryId("movies"),
            path = "/mnt/$id",
            itemsCount = files,
            unmatchedCount = 0,
            brokenCount = 0,
            lastScanCompletedAt = null,
        )

        fun FakeServer.answerFolders(vararg folders: FolderView) =
            answer(FOLDERS, FolderListView(listOf(LibraryFoldersView(LibraryId("movies"), "Movies", MediaKind.MOVIE, folders.toList()))))

        fun server() =
            FakeServer().apply {
                answerFolders(folder("disk1", files = 2000), folder("disk2", files = 304))
                answer("/api/library/movies/nfo", LibraryNfoOptions(writesFiles = false))
            }

        fun FakeServer.presenter(vararg permissions: Permission): LibrariesPresenter {
            val client = client()
            session.writePermissions(permissions.toSet())
            return LibrariesPresenter(client, SettingFormPresenter())
        }

        test("without the permission to manage them there are only names") {
            val server = server()
            showThings(server.presenter(Permission.ViewCollection)) {
                val item = await { it.items != null }.item("movies")
                item.title shouldBe "Movies"
                item.text.shouldBeNull()
                item.canOpen shouldBe false
                item.actions.shouldBeEmpty()
            }
            server.count(HttpMethod.Get, FOLDERS) shouldBe 0
        }

        test("a page has the folders and what can be done") {
            showThings(server().presenter(Permission.ManageCollection), openId = "movies") {
                val page = awaitPage { page -> page.rows.any { it is ThingRow.Switch } }
                page.text shouldBe "2,304 files"
                page.rows.filterIsInstance<ThingRow.Entry>().map { it.title } shouldContainExactly listOf("/mnt/disk1", "/mnt/disk2")
                page.switch("nfo").isOn shouldBe false
                page.actions.map { it.id } shouldContainExactly listOf("rename", "scan")
            }
        }

        test("a folder that the server refuses stays in the field with the reason") {
            val server = server()
            server.answer<CommandAcceptance>("/api/library/movies", CommandAcceptance.Rejected(RejectionReason.TargetNotFound))
            showThings(server.presenter(Permission.ManageCollection), openId = "movies") {
                awaitPage().topic("folder").onOpen()
                enter("folder", "/mnt/disk3")
                awaitForm().onSave()
                val form = awaitForm { it.row("folder").error != null }
                form.mainText shouldBe "Use this folder"
                form.row("folder").error shouldBe "This folder belongs to another library."
            }
        }

        test("the first folder with books asks about looking up details online") {
            val books = Library(LibraryId("books"), MediaKind.BOOK, "Books")
            val lookUp =
                SettingField("books.look_up_details", SettingFieldType.SWITCH, "Look up books online", "Open Library receives the titles.")
            val server = FakeServer()
            server.answer("/api/library", listOf(books))
            server.answer(FOLDERS, FolderListView(listOf(LibraryFoldersView(books.id, "Books", MediaKind.BOOK, emptyList()))))
            val group = SettingGroup("music", fields = listOf(lookUp))
            val section = SettingSection("server", "Server", pages = listOf(SettingPage("metadata", "Metadata", groups = listOf(group))))
            server.answer("/api/settings/pages", SettingPages(listOf(section)))
            val off = SettingValue(value = "false", text = "Off", version = "1")
            server.answer("/api/settings/values", SettingValues(mapOf(lookUp.id to off)))
            server.answer<CommandAcceptance>("/api/library/books", CommandAcceptance.Accepted(JobId(1)))
            showThings(server.presenter(Permission.ManageCollection), openId = "books") {
                awaitPage().topic("folder").onOpen()
                enter("folder", "/mnt/books")
                awaitForm().onSave()
                val question = awaitPage { it.question != null }.question.shouldNotBeNull()
                question.title shouldBe "Look up books online?"
                question.text shouldBe "Open Library receives the titles."
                server.count(HttpMethod.Put, "/api/settings/values") shouldBe 0
                confirm()
                awaitPage { it.question == null }
            }
            server.count(HttpMethod.Put, "/api/settings/values") shouldBe 1
        }

        test("a folder is removed after a question and isn't shown while the server is at it") {
            val server = server()
            server.answer<CommandAcceptance>(DISK_1, CommandAcceptance.Accepted(JobId(1)))
            showThings(server.presenter(Permission.ManageCollection), openId = "movies") {
                val entry = awaitPage().rows.filterIsInstance<ThingRow.Entry>().first()
                entry.remove.shouldNotBeNull().onRun()
                val question = awaitPage { it.question != null }.question.shouldNotBeNull()
                question.title shouldBe "Remove /mnt/disk1?"
                question.text shouldBe "Its titles disappear from the library. The files stay where they are."
                confirm()
                awaitPage { page -> page.question == null && page.rows.count { it is ThingRow.Entry } == 1 }
                val loads = server.count(HttpMethod.Get, FOLDERS)
                server.answerFolders(folder("disk2", files = 304))
                await { server.count(HttpMethod.Get, FOLDERS) > loads }
                awaitPage { it.text == "304 files" }
            }
            server.count(HttpMethod.Delete, DISK_1) shouldBe 1
        }

        test("a scan is started from the menu") {
            val server = server()
            server.answer("/api/library/movies/scan", listOf<CommandAcceptance>(CommandAcceptance.Accepted(JobId(1))))
            showThings(server.presenter(Permission.ManageCollection)) {
                await { it.items != null }.item("movies").actions.run("scan")
                await { it.feedback != null }.feedback?.text shouldBe "Scan started"
            }
        }

        test("a folder that isn't scanned is named although others are") {
            val server = server()
            val answers = listOf(CommandAcceptance.Accepted(JobId(1)), CommandAcceptance.Rejected(RejectionReason.TargetNotFound))
            server.answer<List<CommandAcceptance>>("/api/library/movies/scan", answers)
            showThings(server.presenter(Permission.ManageCollection)) {
                await { it.items != null }.item("movies").actions.run("scan")
                val feedback = await { it.feedback != null }.feedback.shouldNotBeNull()
                feedback.text shouldBe "Scan partially started. No matching library folder or file was found."
                feedback.isError shouldBe true
            }
        }
    })
