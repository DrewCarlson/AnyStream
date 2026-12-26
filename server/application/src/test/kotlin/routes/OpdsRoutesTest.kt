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
package anystream.routes

import anystream.books.BookReader
import anystream.books.ConvertedBooks
import anystream.data.UserSession
import anystream.db.ApiKeyDao
import anystream.db.BookDao
import anystream.db.BookFileDao
import anystream.db.BookInfo
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.metadata.core.ImageScaler
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.testing.mobi6Records
import anystream.metadata.testing.testPicture
import anystream.metadata.testing.writeArchive
import anystream.metadata.testing.writeMobi
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.BookFormat
import anystream.models.api.SearchResponse
import anystream.service.opds.OpdsCatalog
import anystream.service.search.SearchService
import anystream.service.user.ApiKeys
import anystream.util.readingApps
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.request.basicAuth
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.nio.file.FileSystems
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.writeText

private const val PAGE_STREAM = "http://vaemendis.net/opds-pse/stream"
private const val ACQUISITION = "http://opds-spec.org/acquisition"

class OpdsRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val folder = tempdir().toPath()

        fun opdsTest(block: suspend (OpdsClient) -> Unit) =
            testApplication {
                val mediaLinkDao = MediaLinkDao(db)
                val metadataDao = MetadataDao(db)
                val userDao = UserDao(db)
                val bookDao = BookDao(db, metadataDao, TagsDao(db), mediaLinkDao)
                val apiKeys = ApiKeys(ApiKeyDao(db), userDao, CoroutineScope(Dispatchers.Default))
                val search = mockk<SearchService> {
                    coEvery { search("saga", any(), any(), any()) } coAnswers {
                        SearchResponse(books = bookDao.findRecentBooks(5, thirdArg<ContentAccess>(), UserId("user")))
                    }
                }
                val routes = OpdsRoutes(
                    OpdsCatalog(LibraryDao(db), metadataDao, bookDao, search),
                    bookDao,
                    mediaLinkDao,
                    UserAccessDao(db),
                    BookReader(ConvertedBooks(folder.resolve("data"))),
                    MetadataImageStore(folder.resolve("data"), db),
                    ImageScaler(),
                    FileSystems.getDefault(),
                )
                application {
                    install(Authentication) { readingApps(apiKeys, userDao) }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    routing { routes.init(this) }
                }
                val user = library.addUser("user")
                val permissions = setOf<Permission>(Permission.ViewCollection)
                userDao.replacePermissions(user, permissions)
                val (key, _) = apiKeys.create(UserSession(user, permissions), "Reader", isReadOnly = true, expiresAt = null)
                block(OpdsClient(client, key))
            }

        fun useFile(
            id: String,
            file: Path,
        ) = db.execute("UPDATE media_link SET file_path = ? WHERE metadata_id = ?", file.toString(), id)

        fun limitAge() = db.execute("INSERT INTO user_access (user_id, max_age, allows_unrated, all_libraries) VALUES ('user', 6, 0, 1)")

        test("the catalog needs the name of a user and their API key") {
            opdsTest { client ->
                val refused = client.http.get("/opds")
                refused.status shouldBe HttpStatusCode.Unauthorized
                refused.headers[HttpHeaders.WWWAuthenticate].shouldNotBeNull() shouldContain "Basic"
                client.http.get("/opds") { basicAuth("other", client.key) }.status shouldBe HttpStatusCode.Unauthorized
                client.http.get("/opds") { basicAuth("user", "password") }.status shouldBe HttpStatusCode.Unauthorized
                client.http.get("/opds") { basicAuth("USER", client.key) }.status shouldBe HttpStatusCode.OK
                client.get("/opds/").status shouldBe HttpStatusCode.OK

                UserDao(db).replacePermissions(UserId("user"), setOf(Permission.ManageTorrents))
                client.get("/opds").status shouldBe HttpStatusCode.Forbidden
            }
        }

        test("libraries lead to their books, authors and series") {
            opdsTest { client ->
                library.addBook("Zoo", author = "Émile & Co")
                library.addBook("Second", author = "Bea", series = "The <Saga>", number = "2")
                library.addBook("First", author = "Bea", series = "The <Saga>", number = "1")
                val path = "/opds/libraries/${library.libraryId(MediaKind.BOOK).value}"

                val root = client.feed("/opds")
                root.links("search").single() shouldBe "/opds/search.xml"
                root.entryLinks("subsection") shouldContainExactly
                    listOf("/opds/new", "/opds/reading", "$path/books", "$path/authors", "$path/series")
                client.feed(path).titles shouldContainExactly listOf("All books", "Authors", "Series")
                client.feed("$path/books").titles shouldContainExactly listOf("First", "Second", "Zoo")
                client.feed("/opds/new").titles shouldHaveSize 3

                val authors = client.feed("$path/authors")
                authors.titles shouldContainExactly listOf("Bea", "Émile & Co")
                val (bea, emile) = authors.entryLinks("subsection")
                client.feed(bea).titles shouldContainExactly listOf("First", "Second")
                client.feed(emile).titles shouldContainExactly listOf("Zoo")

                val series = client.feed("$path/series")
                series.titles shouldContainExactly listOf("The <Saga>")
                client.feed(series.entryLinks("subsection").single()).titles shouldContainExactly listOf("First", "Second")
                client.get("/opds/libraries/unknown").status shouldBe HttpStatusCode.NotFound

                library.addDirectory(MediaKind.BOOK)
                client.feed("/opds").entryLinks("subsection").run {
                    this shouldHaveSize 4
                    this shouldContain path
                }
            }
        }

        test("long lists have pages") {
            opdsTest { client ->
                (1..51).forEach { library.addBook("Book ${"$it".padStart(2, '0')}", author = "Bea", series = "Series") }
                val path = "/opds/libraries/${library.libraryId(MediaKind.BOOK).value}/books"
                listOf(path, "$path?author=bea", "$path?series=Series").forEach { address ->
                    val first = client.feed(address)
                    first.titles shouldHaveSize 50
                    first.links("previous").shouldBeEmpty()
                    val second = client.feed(first.links("next").single())
                    second.titles shouldContainExactly listOf("Book 51")
                    second.links("next").shouldBeEmpty()
                    client.feed(second.links("previous").single()).titles shouldBe first.titles
                }
            }
        }

        test("books have their description, all files, and where the user stopped") {
            opdsTest { client ->
                library.addBook("comic", format = BookFormat.COMIC, series = "Saga", number = "3", length = 4)
                library.addBookFile(MetadataId("comic"), BookFormat.PDF)
                db.execute("UPDATE metadata SET overview = ? WHERE id = 'comic'", "A & B\u0001 <i>")
                val books = BookDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db))
                val file = books.findFiles(MetadataId("comic"), ContentAccess.All).first()
                client.feed("/opds/reading").titles.shouldBeEmpty()
                books.saveProgress(UserId("user"), MetadataId("comic"), file, position = 2, part = 0f)

                val feed = client.feed("/opds/reading")
                feed.titles shouldContainExactly listOf("comic")
                feed.document
                    .getElementsByTagName("summary")
                    .item(0)
                    .textContent shouldBe "Saga #3\n\nA & B <i>"
                feed.entryLinks(ACQUISITION) shouldHaveSize 2
                val stream = feed.entry.elements("link").single { it.getAttribute("rel") == PAGE_STREAM }
                stream.getAttribute("href") shouldBe "/opds/books/comic/pages/${file.mediaLinkId}/{pageNumber}"
                stream.getAttribute("pse:count") shouldBe "4"
                stream.getAttribute("pse:lastRead") shouldBe "3"
            }
        }

        test("books are found") {
            opdsTest { client ->
                library.addBook("visible", minAge = 6)
                library.addBook("hidden", minAge = 18)
                client.get("/opds/search.xml").bodyAsText() shouldContain "template=\"/opds/search?q={searchTerms}\""
                client.feed("/opds/search?q=saga").titles shouldHaveSize 2
                limitAge()
                client.feed("/opds/search?q=saga").titles shouldContainExactly listOf("visible")
                client.feed("/opds/search?q=").titles.shouldBeEmpty()
            }
        }

        test("books are downloaded and comics are read page by page") {
            opdsTest { client ->
                library.addBook("comic", format = BookFormat.COMIC, length = 2)
                val pages = mapOf("1.jpg" to testPicture(1), "2.jpg" to "not a picture")
                val comic = writeArchive(folder.resolve("Bücher 1.cbz"), pages)
                useFile("comic", comic)
                val feed = client.feed("/opds/new")

                val download = client.get(feed.entryLinks(ACQUISITION).single())
                download.contentType() shouldBe ContentType("application", "vnd.comicbook+zip")
                download.headers[HttpHeaders.ContentDisposition].shouldNotBeNull() shouldContain "B%C3%BCcher"
                download.bodyAsBytes() shouldBe comic.toFile().readBytes()

                val page = feed.entryLinks(PAGE_STREAM).single()
                client.get(page.replace("{pageNumber}", "0")).bodyAsBytes() shouldBe testPicture(1)
                listOf("1", "2", "-1", "x").forEach {
                    client.get(page.replace("{pageNumber}", it)).status shouldBe HttpStatusCode.NotFound
                }
                client.get("/opds/books/comic/cover").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("the original of a MOBI file is downloaded") {
            opdsTest { client ->
                library.addBook("book")
                val file = writeMobi(folder.resolve("The Book.mobi"), mobi6Records("<p>Text</p><script>alert()</script>"))
                useFile("book", file)
                val books = BookDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db))
                val fileId = books.findFiles(MetadataId("book"), ContentAccess.All).single().mediaLinkId
                BookFileDao(db).save(fileId, BookInfo(BookFormat.EPUB, "book", isConverted = true))

                val feed = client.feed("/opds/new")
                val link = feed.entry.elements("link").single { it.getAttribute("rel") == ACQUISITION }
                link.getAttribute("type") shouldBe "application/x-mobipocket-ebook"
                val download = client.get(link.getAttribute("href"))
                download.contentType() shouldBe ContentType("application", "x-mobipocket-ebook")
                download.bodyAsBytes() shouldBe file.toFile().readBytes()
            }
        }

        test("nothing of a book that the user can't see is told") {
            opdsTest { client ->
                val bookId = library.addBook("hidden", author = "Secret", series = "Secret", minAge = 18)
                val other = library.addBook("visible", minAge = 6)
                useFile("hidden", folder.resolve("hidden.epub").apply { writeText("PK") })
                val file = client.feed("/opds/libraries/${library.libraryId(MediaKind.BOOK).value}/books").entryLinks(ACQUISITION).first()
                client.get(file).status shouldBe HttpStatusCode.OK
                client.get(file.replace("/$bookId/", "/$other/")).status shouldBe HttpStatusCode.NotFound

                limitAge()
                val path = "/opds/libraries/${library.libraryId(MediaKind.BOOK).value}"
                client.get(file).status shouldBe HttpStatusCode.NotFound
                client.get("/opds/books/hidden/cover").status shouldBe HttpStatusCode.NotFound
                listOf("/opds/new", "$path/books", "$path/authors", "$path/series").forEach {
                    client.get(it).bodyAsText().run {
                        this shouldNotContain "hidden"
                        this shouldNotContain "Secret"
                    }
                }

                db.execute("UPDATE user_access SET max_age = NULL, all_libraries = 0")
                client.get(path).status shouldBe HttpStatusCode.NotFound
                client.feed("/opds").entryLinks("subsection") shouldContainExactly listOf("/opds/new", "/opds/reading")
            }
        }
    })

private class OpdsClient(
    val http: HttpClient,
    val key: String,
) {
    suspend fun get(path: String): HttpResponse = http.get(path) { basicAuth("user", key) }

    suspend fun feed(path: String): Feed {
        val response = get(path)
        response.status shouldBe HttpStatusCode.OK
        response.contentType()?.withoutParameters() shouldBe ContentType("application", "atom+xml")
        return Feed(response.bodyAsText())
    }
}

private class Feed(
    text: String,
) {
    val document: Element = DocumentBuilderFactory
        .newInstance()
        .newDocumentBuilder()
        .parse(text.byteInputStream())
        .documentElement

    private val entries = document.elements("entry")

    val entry: Element get() = entries.single()

    val titles: List<String> = entries.map { it.elements("title").single().textContent }

    /** Of the feed itself. */
    fun links(relation: String): List<String> = document.addresses(relation)

    fun entryLinks(relation: String): List<String> = entries.flatMap { it.addresses(relation) }

    private fun Element.addresses(relation: String) =
        elements("link").filter { it.getAttribute("rel") == relation }.map { it.getAttribute("href") }
}

/** The direct children with this name. */
private fun Element.elements(name: String): List<Element> = childNodes.toList().filter { it.tagName == name }

private fun NodeList.toList(): List<Element> = (0 until length).mapNotNull { item(it) as? Element }
