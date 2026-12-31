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

import anystream.config.getPath
import anystream.db.TestLibrary
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.StorageFile
import anystream.models.api.StorageFiles
import anystream.models.api.StorageFilesBody
import anystream.models.api.StorageFilesResponse
import anystream.models.api.StorageOverview
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import anystream.models.api.StorageTitles
import anystream.models.api.StorageVersionsResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.setLastModifiedTime

private const val PATH = "/api/storage"

class StorageIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.remove(
            session: String,
            body: StorageRemovalBody,
        ) = client.post("$PATH/remove") {
            withSession(session)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

        suspend fun IntegrationTestScope.files(
            session: String,
            titleId: MetadataId,
            libraryId: LibraryId? = null,
        ): List<StorageFile> =
            client
                .post("$PATH/files") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(StorageFilesBody(listOf(titleId), libraryId))
                }.body<StorageFilesResponse>()
                .files

        test("only those who manage the libraries see and change the storage") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val viewer = signupInvited(admin, "viewer", Permission.ViewCollection)
                listOf("", "/titles", "/versions").forEach { path ->
                    client.get("$PATH$path").status shouldBe HttpStatusCode.Unauthorized
                    client.get("$PATH$path") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                }
                remove(viewer, StorageRemovalBody(listOf(StorageFile(MediaLinkId("movie"), "", 0)))).status shouldBe
                    HttpStatusCode.Forbidden
                listOf("downloads", "previews").forEach {
                    client.delete("$PATH/$it") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                    client.delete("$PATH/$it") { withSession(admin) }.status shouldBe HttpStatusCode.NoContent
                }
            }
        }

        test("the overview tells what each library and disk contains") {
            integrationTest {
                val manager = signupInvited(signupAdmin(), "manager", Permission.ManageCollection)
                val library = TestLibrary(db)
                library.addMovie("movie")
                val movies = library.libraryId(MediaKind.MOVIE)
                getPath("/movie").createDirectories()
                db.execute("UPDATE media_link SET size_bytes = 100")

                val overview = client.get(PATH) { withSession(manager) }.body<StorageOverview>()
                overview.libraries.single { it.id == movies }.run { sizeBytes to files } shouldBe (100L to 1)
                overview.disks
                    .flatMap { it.folders }
                    .single { it.libraryId == movies }
                    .run { path to sizeBytes } shouldBe ("/movie" to 100L)
                // The folder of the library is on the same disk as the data of the server.
                val disk = overview.disks.single { it.totalBytes != null }
                disk.hasServerFiles shouldBe true
                disk.folders.map { it.path } shouldContain "/movie"
                overview.downloads shouldBe StorageFiles(0, 0)
                overview.arePreviewsEnabled shouldBe true
            }
        }

        test("titles and versions are listed by page and removed from the library") {
            integrationTest {
                val manager = signupInvited(signupAdmin(), "manager", Permission.ManageCollection)
                val library = TestLibrary(db)
                val movie = library.addMovie("movie")
                val copy = library.addFile(movie)
                library.addShow("show", mapOf(1 to 2))
                db.execute("UPDATE media_link SET size_bytes = CASE WHEN id = ? THEN 50 ELSE 100 END", copy.value)

                suspend fun titles(query: String = "") = client.get("$PATH/titles$query") { withSession(manager) }.body<StorageTitles>()

                suspend fun versions() = client.get("$PATH/versions") { withSession(manager) }.body<StorageVersionsResponse>()

                titles("?limit=1").run {
                    total shouldBe 2
                    titles.single().run { Triple(title, sizeBytes, files) } shouldBe Triple("show", 200L, 2)
                }
                titles("?limit=1&offset=1").titles.single().id shouldBe movie
                titles("?unwatchedDays=30").titles.shouldBeEmpty()
                client.get("$PATH/titles?unwatchedDays=x") { withSession(manager) }.status shouldBe HttpStatusCode.UnprocessableEntity
                versions().run {
                    total shouldBe 1
                    titles.single().files.map { it.mediaLink.sizeBytes } shouldBe listOf(100L, 50L)
                }

                remove(manager, StorageRemovalBody(emptyList())).status shouldBe HttpStatusCode.UnprocessableEntity
                remove(manager, StorageRemovalBody(listOf(StorageFile(MediaLinkId("unknown"), "", 0)))).status shouldBe
                    HttpStatusCode.NotFound
                remove(manager, StorageRemovalBody(listOf(StorageFile(copy, "", 0)))).body<StorageRemovalResponse>() shouldBe
                    StorageRemovalResponse(1)
                versions().titles.shouldBeEmpty()
                files(manager, movie, library.libraryId(MediaKind.MOVIE)).map { it.sizeBytes } shouldBe listOf(100L)
                files(manager, movie, library.libraryId(MediaKind.TV)).shouldBeEmpty()
                remove(
                    manager,
                    StorageRemovalBody(files(manager, MetadataId("show"))),
                ).body<StorageRemovalResponse>() shouldBe
                    StorageRemovalResponse(2)
                titles().titles.map { it.id } shouldBe listOf(movie)
            }
        }

        test("only administrators delete files from the disk") {
            integrationTest {
                val admin = signupAdmin()
                val manager = signupInvited(admin, "manager", Permission.ManageCollection)
                val library = TestLibrary(db)
                val movie = library.addMovie("movie")
                library.addMovie("other")
                db.execute("UPDATE media_link SET file_path = '/movie/' || id || '.mkv'")
                val files = db.fetch("SELECT file_path FROM media_link").map { getPath(it.get(0, String::class.java)) }
                files.forEach {
                    it.parent.createDirectories()
                    it.createFile()
                }
                db.execute("UPDATE media_link SET size_bytes = 0, modified_at = ?", files.first().getLastModifiedTime().toMillis())
                files.forEach { it.setLastModifiedTime(files.first().getLastModifiedTime()) }
                val body = StorageRemovalBody(files(admin, movie), deleteFiles = true)

                remove(manager, body).status shouldBe HttpStatusCode.Forbidden
                files.all { it.exists() } shouldBe true

                // Scanned again after the user has seen it.
                val old = body.files.map { StorageFile(it.id, it.path, sizeBytes = 5, it.modifiedAt) }
                remove(admin, StorageRemovalBody(old, deleteFiles = true)).body<StorageRemovalResponse>() shouldBe
                    StorageRemovalResponse(removedFiles = 0, failedFiles = 1)
                files.all { it.exists() } shouldBe true

                remove(admin, body).body<StorageRemovalResponse>() shouldBe StorageRemovalResponse(1)
                files.count { it.exists() } shouldBe 1
                remove(admin, body).status shouldBe HttpStatusCode.NotFound
            }
        }
    })
