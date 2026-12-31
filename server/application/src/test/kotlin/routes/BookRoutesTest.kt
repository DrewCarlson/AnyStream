/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.routes

import anystream.books.BookReader
import anystream.books.ConvertedBooks
import anystream.books.PdfPages
import anystream.data.UserSession
import anystream.db.BookDao
import anystream.db.BookFileDao
import anystream.db.BookInfo
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.json
import anystream.metadata.testing.epubEntries
import anystream.metadata.testing.mobi6Records
import anystream.metadata.testing.pdfColor
import anystream.metadata.testing.testPdf
import anystream.metadata.testing.testPicture
import anystream.metadata.testing.writeArchive
import anystream.metadata.testing.writeMobi
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.api.MarkBookFinished
import anystream.models.api.OpenBookBody
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReaderTheme
import anystream.models.api.ReadingProgress
import anystream.models.api.SaveReadingProgress
import anystream.service.book.BookSessions
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.nio.file.FileSystems
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation

class BookRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val folder = tempdir().toPath()

        val userDao by bindForTest({ UserDao(db) })
        val viewer = setOf<Permission>(Permission.ViewCollection)

        fun bookTest(block: suspend (HttpClient) -> Unit) =
            testApplication {
                val mediaLinkDao = MediaLinkDao(db)
                val userDao = UserDao(db)
                val routes = BookRoutes(
                    BookDao(db, MetadataDao(db), TagsDao(db), mediaLinkDao),
                    UserAccessDao(db),
                    userDao,
                    mediaLinkDao,
                    BookReader(ConvertedBooks(folder.resolve("data"))),
                    PdfPages(folder.resolve("data")),
                    BookSessions(),
                    FileSystems.getDefault(),
                )
                application {
                    install(ContentNegotiation) { json(json) }
                    install(Authentication) {
                        bearer { authenticate { UserSession(UserId(it.token), userDao.fetchPermissions(UserId(it.token))) } }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    routing { routes.init(this) }
                }
                userDao.replacePermissions(library.addUser("user"), viewer)
                block(createClient { install(ClientContentNegotiation) { json(json) } })
            }

        /** Puts [file] in the place of the one that the test library made up. */
        fun useFile(
            id: String,
            file: Path,
        ) = db.execute("UPDATE media_link SET file_path = ? WHERE metadata_id = ?", file.toString(), id)

        suspend fun HttpClient.open(id: String): HttpResponse =
            post("/books/$id/open") {
                bearerAuth("user")
                contentType(ContentType.Application.Json)
                setBody(OpenBookBody())
            }

        /** Without a login, like a frame or another app. */
        suspend fun HttpClient.content(url: String): HttpResponse = get(url.removePrefix("/api"))

        test("the chapters of an EPUB can't run or load anything") {
            bookTest { client ->
                library.addBook("epub", length = 2)
                val files = mapOf("OEBPS/style.css" to "p {}", "OEBPS/code.js" to "alert()")
                useFile("epub", writeArchive(folder.resolve("The Book.epub"), epubEntries(files = files)))

                val open = client.open("epub").body<OpenBookResponse>()
                open.chapters shouldHaveSize 2
                open.pageUrl.shouldBeNull()
                open.chapters.first().url shouldEndWith "/epub/OEBPS/text/chapter%201.xhtml"
                val chapter = client.content(open.chapters.first().url)
                chapter.status shouldBe HttpStatusCode.OK
                chapter.headers["Content-Security-Policy"].shouldNotBeNull().run {
                    this shouldContain "default-src 'none'"
                    this shouldContain "script-src 'none'"
                    this shouldContain "sandbox allow-same-origin"
                }
                chapter.headers["X-Content-Type-Options"] shouldBe "nosniff"
                chapter.bodyAsText() shouldNotContain "<style>"
                val styled = client.content("${open.chapters.first().url}?${ReaderStyle(ReaderTheme.LIGHT, 150).query}")
                styled.headers["Content-Security-Policy"] shouldBe chapter.headers["Content-Security-Policy"]
                styled.bodyAsText() shouldContain "font-size: 150%"
                val inColumns = client.content("${open.chapters.first().url}?${ReaderStyle(hasTwoPages = true).query}")
                inColumns.bodyAsText() shouldContain "columns: auto 2"
                client.content("${open.chapters.first().url}?theme=BLUE&size=1").bodyAsText() shouldBe chapter.bodyAsText()
                val folderUrl = open.chapters
                    .first()
                    .url
                    .substringBefore("/text/")
                client.content("$folderUrl/style.css").bodyAsText() shouldBe "p {}"
                client.content("$folderUrl/code.js").status shouldBe HttpStatusCode.NotFound
                client.content("$folderUrl/%2E%2E%2F%2E%2E%2Fsecret.css").status shouldBe HttpStatusCode.NotFound

                val file = client.content(open.fileUrl)
                file.headers[HttpHeaders.ContentDisposition].shouldNotBeNull() shouldContain "attachment"
                file.contentType() shouldBe ContentType("application", "epub+zip")
            }
        }

        test("a MOBI file is read like an EPUB and downloaded as it is") {
            bookTest { client ->
                library.addBook("book")
                val file = writeMobi(folder.resolve("The Book.mobi"), mobi6Records("<p>Text</p><script>alert()</script>"))
                useFile("book", file)
                val books = BookDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db))
                val fileId = books.findFiles(MetadataId("book"), ContentAccess.All).single().mediaLinkId
                BookFileDao(db).save(fileId, BookInfo(BookFormat.EPUB, "book", isConverted = true))

                val open = client.open("book").body<OpenBookResponse>()
                val chapter = client.content(open.chapters.single().url)
                chapter.contentType()?.withoutParameters() shouldBe ContentType.Text.Html
                chapter.bodyAsText() shouldContain "<p>Text</p>"
                chapter.headers["Content-Security-Policy"].shouldNotBeNull() shouldContain "script-src 'none'"

                val download = client.content(open.fileUrl)
                download.contentType() shouldBe ContentType("application", "x-mobipocket-ebook")
                download.headers[HttpHeaders.ContentDisposition].shouldNotBeNull() shouldContain "The%20Book.mobi"
                download.bodyAsBytes() shouldBe file.toFile().readBytes()
            }
        }

        test("comics are read page by page") {
            bookTest { client ->
                library.addBook("comic", format = BookFormat.COMIC, length = 2)
                val pages = mapOf("1.jpg" to testPicture(1), "2.jpg" to "not a picture")
                useFile("comic", writeArchive(folder.resolve("comic.cbz"), pages))
                val url = client
                    .open("comic")
                    .body<OpenBookResponse>()
                    .pageUrl
                    .shouldNotBeNull()
                client.content("${url}0").bodyAsBytes() shouldBe testPicture(1)
                listOf("1", "2", "-1", "x").forEach { client.content(url + it).status shouldBe HttpStatusCode.NotFound }
            }
        }

        test("a PDF is read page by page and stays as it is") {
            bookTest { client ->
                library.addBook("pdf", format = BookFormat.PDF, length = 3)
                val file = folder.resolve("pages.pdf").apply { writeBytes(testPdf(pdfColor(1, 0, 0), pdfColor(0, 0, 1))) }
                useFile("pdf", file)
                val open = client.open("pdf").body<OpenBookResponse>()
                open.file.hasPages shouldBe true
                val url = open.pageUrl.shouldNotBeNull()

                suspend fun widthOf(address: String) = ImageIO.read(client.content(address).bodyAsBytes().inputStream()).width
                client.content("${url}0?width=900").run {
                    contentType() shouldBe ContentType.Image.JPEG
                    headers["X-Content-Type-Options"] shouldBe "nosniff"
                }
                widthOf("${url}0?width=900") shouldBe 1_280
                widthOf("${url}1") shouldBe 1_920
                widthOf("${url}1?width=99999999") shouldBe 1_920
                // The last one is gone since the file was scanned.
                listOf("2", "3", "-1", "x").forEach { client.content(url + it).status shouldBe HttpStatusCode.NotFound }
                file.readBytes() shouldBe testPdf(pdfColor(1, 0, 0), pdfColor(0, 0, 1))

                db.execute("INSERT INTO user_access (user_id, max_age, allows_unrated, all_libraries) VALUES ('user', 6, 0, 1)")
                // Also when it was already drawn.
                client.content("${url}0?width=900").status shouldBe HttpStatusCode.NotFound
                client.content("${url.replace("/content/", "/content/0")}0").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a damaged PDF has no pages, but can still be given to another app") {
            bookTest { client ->
                library.addBook("pdf", format = BookFormat.PDF, length = 2)
                useFile("pdf", folder.resolve("damaged.pdf").apply { writeText("%PDF-") })
                val open = client.open("pdf").body<OpenBookResponse>()
                client.content("${open.pageUrl}0").status shouldBe HttpStatusCode.NotFound
                client.content(open.fileUrl).bodyAsText() shouldBe "%PDF-"

                library.addBook("unknown", format = BookFormat.PDF, length = 0)
                useFile("unknown", folder.resolve("unknown.pdf").apply { writeText("%PDF-") })
                client.open("unknown").body<OpenBookResponse>().run {
                    file.hasPages shouldBe false
                    pageUrl.shouldBeNull()
                }
            }
        }

        test("an open book is hidden once its user can't see it anymore") {
            bookTest { client ->
                library.addBook("pdf", format = BookFormat.PDF)
                val file = folder.resolve("book.pdf").apply { writeText("%PDF-") }
                useFile("pdf", file)
                val open = client.open("pdf").body<OpenBookResponse>()
                client.content(open.fileUrl).run {
                    bodyAsText() shouldBe "%PDF-"
                    headers[HttpHeaders.ContentDisposition].shouldNotBeNull() shouldContain "inline"
                }
                client.content(open.fileUrl.replace("/content/", "/content/0")).status shouldBe HttpStatusCode.NotFound
                client.get("/books/pdf").status shouldBe HttpStatusCode.Unauthorized

                db.execute("INSERT INTO user_access (user_id, max_age, allows_unrated, all_libraries) VALUES ('user', 6, 0, 1)")
                client.content(open.fileUrl).status shouldBe HttpStatusCode.NotFound
                client.open("pdf").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("an open book is hidden once its user loses the permission to see it") {
            bookTest { client ->
                val userDao = UserDao(db)
                val user = UserId("user")
                library.addBook("pdf", format = BookFormat.PDF)
                useFile("pdf", folder.resolve("permission.pdf").apply { writeText("%PDF-") })
                db.execute("INSERT INTO user_access (user_id, max_age, allows_unrated, all_libraries) VALUES ('user', 6, 0, 1)")
                // Limits don't apply to those who manage the collection.
                userDao.replacePermissions(user, setOf(Permission.ViewCollection, Permission.ManageCollection))
                val open = client.open("pdf").body<OpenBookResponse>()
                client.content(open.fileUrl).status shouldBe HttpStatusCode.OK
                userDao.replacePermissions(user, setOf(Permission.ViewCollection))
                client.content(open.fileUrl).status shouldBe HttpStatusCode.NotFound

                db.execute("DELETE FROM user_access")
                client.content(open.fileUrl).status shouldBe HttpStatusCode.OK
                userDao.replacePermissions(user, setOf(Permission.ManageTorrents))
                client.content(open.fileUrl).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("an open book is hidden once its user can't log in anymore") {
            bookTest { client ->
                library.addBook("pdf", format = BookFormat.PDF)
                useFile("pdf", folder.resolve("Bücher.pdf").apply { writeText("%PDF-") })
                val open = client.open("pdf").body<OpenBookResponse>()
                client.content(open.fileUrl).run {
                    status shouldBe HttpStatusCode.OK
                    headers[HttpHeaders.ContentDisposition].shouldNotBeNull() shouldContain "B%C3%BCcher.pdf"
                }
                db.execute("UPDATE user SET disabled = 1 WHERE id = 'user'")
                client.content(open.fileUrl).status shouldBe HttpStatusCode.NotFound
                db.execute("UPDATE user SET disabled = 0 WHERE id = 'user'")
                client.content(open.fileUrl).status shouldBe HttpStatusCode.OK

                userDao.replacePermissions(library.addUser("owner"), viewer)
                db.execute("UPDATE user SET household_id = 'owner' WHERE id = 'user'")
                client.content(open.fileUrl).status shouldBe HttpStatusCode.OK
                db.execute("UPDATE user SET disabled = 1 WHERE id = 'owner'")
                client.content(open.fileUrl).status shouldBe HttpStatusCode.NotFound
                db.execute("DELETE FROM user WHERE id = 'user'")
                client.content(open.fileUrl).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("an open book follows the current permissions of its user and of the user who manages them") {
            bookTest { client ->
                library.addBook("pdf", format = BookFormat.PDF)
                useFile("pdf", folder.resolve("current.pdf").apply { writeText("%PDF-") })
                val user = UserId("user")
                db.execute("INSERT INTO user_access (user_id, max_age, allows_unrated, all_libraries) VALUES ('user', 6, 0, 1)")
                val manager = viewer + Permission.ManageCollection
                userDao.replacePermissions(user, manager)
                val open = client.open("pdf").body<OpenBookResponse>()

                suspend fun check(
                    userId: UserId,
                    permissions: Set<Permission>,
                    status: HttpStatusCode,
                ) {
                    userDao.replacePermissions(userId, permissions)
                    client.content(open.fileUrl).status shouldBe status
                }
                check(user, manager, HttpStatusCode.OK)
                check(user, viewer, HttpStatusCode.NotFound)
                db.execute("DELETE FROM user_access")
                check(user, viewer, HttpStatusCode.OK)
                check(user, emptySet(), HttpStatusCode.NotFound)
                check(user, viewer, HttpStatusCode.OK)

                val owner = library.addUser("owner")
                db.execute("UPDATE user SET household_id = 'owner' WHERE id = 'user'")
                check(owner, viewer, HttpStatusCode.OK)
                check(owner, emptySet(), HttpStatusCode.NotFound)
            }
        }

        test("damaged books are not opened") {
            bookTest { client ->
                library.addBook("epub")
                useFile("epub", folder.resolve("damaged.epub").apply { writeText("PK") })
                client.open("epub").run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldContain "damaged"
                }
                client.open("unknown").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("progress is saved for the user") {
            bookTest { client ->
                library.addBook("comic", format = BookFormat.COMIC, length = 4)

                suspend fun book() = client.get("/books/comic") { bearerAuth("user") }.body<BookResponse>()

                suspend fun put(
                    path: String,
                    body: Any,
                ) = client.put("/books/$path") {
                    bearerAuth("user")
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                val file = book().files.single().mediaLinkId
                put("comic/progress", SaveReadingProgress(file, 1)).body<ReadingProgress>().progress shouldBe 0.5f
                book().book.progress?.position shouldBe 1
                put("comic/progress", SaveReadingProgress(MediaLinkId("other"), 1)).status shouldBe HttpStatusCode.NotFound
                put("comic/finished", MarkBookFinished(true)).status shouldBe HttpStatusCode.OK
                book().book.progress?.isFinished shouldBe true
                put("comic/finished", MarkBookFinished(false)).status shouldBe HttpStatusCode.OK
                book().book.progress.shouldBeNull()
                put("unknown/finished", MarkBookFinished(true)).status shouldBe HttpStatusCode.NotFound
                book().book.id shouldBe MetadataId("comic")
            }
        }
    })
