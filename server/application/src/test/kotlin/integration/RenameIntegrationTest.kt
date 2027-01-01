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
package anystream.integration

import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.RenameDao
import anystream.db.TestLibrary
import anystream.json
import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.LibraryImportRow
import anystream.models.LibraryRename
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.RenameFilter
import anystream.models.api.RenameKind
import anystream.models.api.RenamePage
import anystream.models.api.RenameRequest
import anystream.models.api.RenameResponse
import anystream.models.api.RenameScope
import anystream.models.api.RenameSelection
import anystream.models.api.RenameTab
import anystream.models.api.RenameToken
import anystream.service.rename.Entry
import anystream.service.rename.Manifest
import anystream.service.rename.Move
import anystream.service.rename.identity
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val BASE = "/api/library/renames"

private suspend inline fun <reified T> IntegrationTestScope.rename(
    session: String,
    action: String,
    request: T,
): RenameResponse =
    client
        .post("$BASE/$action") {
            withSession(session)
            contentType(ContentType.Application.Json)
            setBody(request)
        }.body()

private fun RenamePage.select(vararg keys: String) = RenameRequest(plan, revision, selection = RenameSelection.INCLUDE, keys = keys.toSet())

private fun IntegrationTestScope.putFile(
    id: MediaLinkId,
    path: String,
) {
    val file = fs.getPath(path)
    file.parent.createDirectories()
    file.writeText("video")
    db.execute(
        "UPDATE media_link SET file_path = ?, size_bytes = 5, modified_at = ?, lifecycle_state = 'READY' WHERE id = ?",
        path,
        file.getLastModifiedTime().toMillis(),
        id.value,
    )
}

class RenameIntegrationTest :
    FunSpec({
        test("only the manager who prepared a preview can apply it, and previews never write") {
            integrationTest {
                val manager = signupAdmin()
                val viewer = signupInvited(manager, "viewer", Permission.ViewCollection)
                val other = signupInvited(manager, "other", Permission.ManageCollection)
                client.get("$BASE/history") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                val library = TestLibrary(db)
                val movie = library.addMovie("Alien", hasFile = false)
                val id = library.addFile(movie)
                val original = "/movie/Alen (1979).mkv"
                putFile(id, original)
                db.execute("UPDATE metadata SET first_available_at = '1979-05-25T00:00:00.000000000Z' WHERE id = ?", movie.value)
                val scope = RenameScope(library.libraryId(MediaKind.MOVIE))
                val page = rename(manager, "plans", scope).page!!
                page.items.single().proposed shouldBe "Alien (1979).mkv"
                val select = page.select(id.value)
                rename(other, "page", select).page shouldBe null
                val selected = rename(manager, "page", select).page!!
                rename(manager, "page", select).page shouldBe null
                val preview = rename(manager, "review", RenameRequest(selected.plan, selected.revision)).review!!
                rename(other, "apply", RenameToken(preview.token)).run shouldBe null
                fs.getPath(original).readText() shouldBe "video"
                RenameDao(db).originals(listOf(id)) shouldBe emptyList()
                val target = fs.getPath("/movie/Alien (1979).mkv")
                target.writeText("other")
                val token = RenameToken(preview.token)
                rename(manager, "apply", token)
                val result = awaitValue("refusal") { rename(manager, "status", token).run?.takeIf { it.finished } }
                result.completed shouldBe 0
                target.readText() shouldBe "other"
                fs.getPath(original).readText() shouldBe "video"
                MediaLinkDao(db).findById(id)?.filePath shouldBe original
            }
        }

        test("an unmatched file can be edited without sending a match or accepting an unsafe name") {
            integrationTest {
                val manager = signupAdmin()
                val library = TestLibrary(db)
                val id = library.addFile(library.addMovie("Arrival", hasFile = false))
                val file = "/movie/[fox] Arrival Arrival (2016).mkv"
                putFile(id, file)
                db.execute("UPDATE media_link SET metadata_id = NULL WHERE id = ?", id.value)
                val scope = RenameScope(library.libraryId(MediaKind.MOVIE))
                val start = rename(manager, "plans", scope).page!!
                val request = RenameRequest(start.plan, start.revision, RenameFilter(RenameTab.UNMATCHED))
                val page = rename(manager, "page", request).page!!
                page.items
                    .single()
                    .suggestions
                    .first()
                    .query shouldBe "Arrival (2016)"
                val edit = request.copy(selection = RenameSelection.EDIT, keys = setOf(id.value))
                rename(manager, "page", edit.copy(name = "../bad.mkv")).page shouldBe null
                rename(manager, "page", edit.copy(name = "Arrival.mp4")).page shouldBe null
                val selected = rename(manager, "page", edit.copy(name = "Arrival (2016).mkv")).page!!
                val changes = rename(manager, "review", request.copy(revision = selected.revision)).review!!
                changes.changes.single().to shouldBe "Arrival (2016).mkv"
                val before = MediaLinkDao(db).findById(id)!!
                before.filePath shouldBe file
                before.metadataId shouldBe null
                val token = RenameToken(changes.token)
                rename(manager, "apply", token)
                val result = awaitValue("manual rename") { rename(manager, "status", token).run?.takeIf { it.finished } }
                result.completed shouldBe 1
                MediaLinkDao(db).findById(id) shouldBe before.copy(filePath = "/movie/Arrival (2016).mkv")
            }
        }

        test("startup rolls back a move interrupted before the database commit") {
            integrationTest {
                val library = TestLibrary(db)
                val title = library.addMovie("Alien", hasFile = false)
                val id = library.addFile(title)
                val movies = library.libraryId(MediaKind.MOVIE)
                val root = LibraryDao(db).fetchLibraryRootDirectories(movies).single()
                val directory = fs.getPath(root.filePath)
                val file = directory.resolve("Old.mkv")
                putFile(id, file.toString())
                val link = MediaLinkDao(db).findById(id)
                val step = Move("Old.mkv", "New.mkv", file.identity())
                val entry = Entry(step.from, step.to, step.identity, null, link, null)
                val manifest = Manifest(root, directory.identity(), title, listOf(entry), listOf(step), emptyList())
                val dao = RenameDao(db)
                dao.begin(LibraryRename("interrupted/0", "owner", 1L, json.encodeToString(manifest), false))
                Files.move(file, directory.resolve(step.to))
                graph.renameExecutor.recover()
                file.readText() shouldBe "video"
                dao.pending() shouldBe emptyList()
                MediaLinkDao(db).findById(id) shouldBe link
            }
        }

        test("a season preview excludes other seasons and rechecks companions before moving") {
            integrationTest {
                val manager = signupAdmin()
                val library = TestLibrary(db)
                val show = library.addShow("Severance", mapOf(1 to 1, 2 to 1), hasFile = { _, _ -> false })
                val tv = library.libraryId(MediaKind.TV)
                val root = LibraryDao(db).fetchLibraryRootDirectories(tv).single().filePath
                val first = library.addFile(MetadataId("Severance-s1e1"), show)
                val second = library.addFile(MetadataId("Severance-s2e1"), show)
                val stem = "$root/Severence.S01E01"
                putFile(first, "$stem.mkv")
                putFile(second, "$root/Severence.S02E01.mkv")
                val scope = RenameScope(tv, titleId = MetadataId("Severance-s1"))
                val page = rename(manager, "plans", scope).page!!
                page.items.single().proposed shouldBe "Severance.S01E01.mkv"
                val selected = rename(manager, "page", page.select(first.value)).page!!
                val review = rename(manager, "review", RenameRequest(selected.plan, selected.revision)).review!!
                val token = RenameToken(review.token)
                fs.getPath("$stem.en.srt").writeText("late")
                rename(manager, "apply", token)
                val result = awaitValue("stale companions") { rename(manager, "status", token).run?.takeIf { it.finished } }
                result.completed shouldBe 0
                fs.getPath("$stem.mkv").readText() shouldBe "video"
                fs.getPath("$stem.en.srt").readText() shouldBe "late"
            }
        }

        test("video, subtitle and title folder move together, retain IDs, and can be undone") {
            integrationTest {
                val manager = signupAdmin()
                val library = TestLibrary(db)
                val movie = library.addMovie("Alien", hasFile = false)
                val movies = library.libraryId(MediaKind.MOVIE)
                val directories = LibraryDao(db)
                val root = directories.fetchLibraryRootDirectories(movies).single()
                val folder = directories.insertDirectory(root.id, movies, "/movie/Old")
                val id = library.addFile(movie, directory = folder)
                val original = "/movie/Old/Alen.1979.mkv"
                putFile(id, original)
                fs.getPath("/movie/Old/Alen.1979.en.forced.srt").writeText("subtitle")
                db.execute("UPDATE metadata SET first_available_at = '1979-05-25T00:00:00.000000000Z' WHERE id = ?", movie.value)
                val pattern = "{Movie Title} ({Release Year})"
                LibraryImportDao(db).save(
                    LibraryImportRow(
                        movies,
                        titleFolderPattern = pattern,
                        filePattern = pattern,
                        colonStyle = ColonStyle.SMART,
                        episodeStyle = EpisodeStyle.PREFIXED_RANGE,
                    ),
                )
                val before = MediaLinkDao(db).findById(id)!!
                val page = rename(manager, "plans", RenameScope(movies)).page!!
                val directory = page.items.single { it.kind == RenameKind.TITLE_FOLDER }
                val selected = rename(manager, "page", page.select(directory.key, id.value)).page!!
                val preview = rename(manager, "review", RenameRequest(selected.plan, selected.revision)).review!!
                preview.files shouldBe 2
                preview.folders shouldBe 1
                val token = RenameToken(preview.token)
                rename(manager, "apply", token)
                val result = awaitValue("rename") { rename(manager, "status", token).run?.takeIf { it.finished } }
                result.issues shouldBe emptyList()
                result.completed shouldBe 1
                rename(manager, "apply", token).run shouldBe result
                val target = "/movie/Alien (1979)/Alien (1979)"
                fs.getPath("$target.en.forced.srt").readText() shouldBe "subtitle"
                fs.getPath("$target.mkv").readText() shouldBe "video"
                fs.getPath(original).exists() shouldBe false
                MediaLinkDao(db).findById(id) shouldBe before.copy(filePath = "$target.mkv")
                directories.fetchDirectory(folder.id)?.filePath shouldBe "/movie/Alien (1979)"
                RenameDao(db).originals(listOf(id)).single().stem shouldBe "Alen.1979"
                val settings = LibraryImportDao(db)
                settings.save(checkNotNull(settings.find(movies)).copy(filePattern = "$pattern {Original Filename}"))
                val next = rename(manager, "plans", RenameScope(movies)).page!!
                next.items.single { it.fileId == id }.proposed shouldBe "Alien (1979) Alen.1979.mkv"
                val undo = RenameToken(rename(manager, "undo", token).review!!.token)
                rename(manager, "apply", undo)
                val restored = awaitValue("undo") { rename(manager, "status", undo).run?.takeIf { it.finished } }
                restored.issues shouldBe emptyList()
                fs.getPath(original).readText() shouldBe "video"
                MediaLinkDao(db).findById(id) shouldBe before
            }
        }
    })
