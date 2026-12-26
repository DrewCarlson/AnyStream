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
package anystream.metadata.providers.wire

import anystream.db.ASK_WIRE_FOR_BOOKS_SETTING
import anystream.db.SettingsDao
import anystream.metadata.providers.openlibrary.OpenLibrary
import anystream.metadata.providers.openlibrary.OpenLibraryAuthor
import anystream.metadata.providers.openlibrary.OpenLibraryBook
import anystream.metadata.providers.openlibrary.OpenLibraryCover
import anystream.metadata.providers.openlibrary.OpenLibraryMatch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import wire.client.WireApiClient

private const val BOOK = """{
    "openLibraryId": "OL100W",
    "title": "The Sand Planet",
    "year": 1965,
    "authors": [{"openLibraryId": "OL7A", "name": "Ann Writer"}, {"name": "Unknown"}],
    "genres": ["Science fiction"],
    "descriptions": [
        {"text": "Sand", "language": "de", "source": {"provider": "openlibrary"}},
        {
            "text": "A story about sand.",
            "language": "en",
            "source": {"provider": "wikipedia", "url": "https://en.wikipedia.org/wiki/Sand", "license": "CC-BY-SA-4.0"}
        }
    ],
    "pictures": [
        {"type": "Cover", "url": "https://covers.openlibrary.org/b/id/42-L.jpg?default=false", "source": {"provider": "openlibrary"}}
    ]
}"""

private const val EDITION = """{
    "title": "The Sand Planet",
    "book": {"openLibraryId": "OL100W", "title": "The Sand Planet"},
    "pictures": [
        {"type": "Cover", "url": "https://covers.openlibrary.org/b/id/44-L.jpg?default=false", "source": {"provider": "openlibrary"}}
    ]
}"""

private const val AUTHOR = """{
    "openLibraryId": "OL7A",
    "name": "Ann Writer",
    "biographies": [{"text": "She wrote about sand.", "language": "en", "source": {"provider": "openlibrary"}}],
    "pictures": [
        {
            "type": "Photo",
            "url": "https://upload.wikimedia.org/ann.jpg",
            "source": {"provider": "wikimediacommons", "license": "CC-BY-4.0", "author": "Bob"}
        }
    ]
}"""

private fun search(score: Double) = """{"results": [{"key": "OL100W", "title": "The Sand Planet", "score": $score}]}"""

private val found = OpenLibraryBook(
    workId = "OL100W",
    description = "A story about sand.\n\nSource: Wikipedia, https://en.wikipedia.org/wiki/Sand (CC-BY-SA-4.0)",
    genres = listOf("Science fiction"),
    year = 1965,
    coverId = 42,
    authorIds = listOf("OL7A"),
)
private val other = OpenLibraryBook("OL9W", null, emptyList(), null, null, emptyList())

class BookCatalogTest :
    FunSpec({
        val answers = mutableMapOf<String, String>()
        var failure: HttpStatusCode? = null
        val openLibrary = mockk<OpenLibrary>()
        val engine = MockEngine { request ->
            val answer = answers[request.url.encodedPath]
            respond(
                content = answer.orEmpty(),
                status = failure ?: if (answer == null) HttpStatusCode.NotFound else HttpStatusCode.OK,
                headers = headersOf("Content-Type", "application/json"),
            )
        }
        val settings = mockk<SettingsDao>()

        // One that was slow asks for no authors for a while.
        fun createCatalog() =
            BookCatalog(WireApiClient(HttpClient(engine) { defaultRequest { url("https://wire.test") } }), openLibrary, settings)
        val catalog = createCatalog()

        beforeTest {
            failure = null
            answers.clear()
            answers["/book/OL100W"] = BOOK
            answers["/book/edition/9780441013593"] = EDITION
            answers["/book/author/OL7A"] = AUTHOR
            answers["/book/search"] = search(score = 0.95)
            clearMocks(openLibrary, settings)
            coEvery { settings.getBoolean(ASK_WIRE_FOR_BOOKS_SETTING, any()) } returns true
            coEvery { openLibrary.findBook(any(), any(), any()) } returns other
            coEvery { openLibrary.getBook(any()) } returns other
            coEvery { openLibrary.getAuthor(any()) } returns null
        }

        test("a book is found by its ISBN or its names, with the credit for its text") {
            catalog.findBook("Another title", "", "9780441013593") shouldBe found.copy(coverId = 44)
            catalog.findBook("The Sand Planet", "Ann Writer", "9780306406157") shouldBe found
            catalog.getBook("OL100W") shouldBe found
            coVerify(exactly = 0) { openLibrary.findBook(any(), any(), any()) }
            coVerify(exactly = 0) { openLibrary.getBook(any()) }
        }

        test("the covers of all editions can be chosen, each once") {
            fun edition(cover: Int) =
                """{"title": "Sand", "language": "de", "pictures": [
                    {"type": "Cover", "url": "https://covers.openlibrary.org/b/id/$cover-L.jpg", "source": {"provider": "openlibrary"}}
                ]}"""
            answers["/book/OL100W"] =
                BOOK.replace("\"year\": 1965,", "\"year\": 1965, \"editions\": [${edition(42)}, ${edition(45)}],")
            catalog.findCovers("OL100W") shouldBe listOf(OpenLibraryCover(42), OpenLibraryCover(45, "de"))
            coEvery { openLibrary.findCovers("OL1W") } returns listOf(OpenLibraryCover(1))
            catalog.findCovers("OL1W") shouldBe listOf(OpenLibraryCover(1))
        }

        test("an author has no picture that needs a credit") {
            catalog.getAuthor("OL7A") shouldBe OpenLibraryAuthor("Ann Writer", "She wrote about sand.", pictureId = null)
        }

        test("Open Library is asked when Wire isn't sure or doesn't know a book") {
            answers["/book/search"] = search(score = 0.8)
            catalog.findBook("The Sand Planet", "Ann Writer", null) shouldBe other
            catalog.findBook("The Sand Planet", "", null) shouldBe other
            catalog.getBook("OL9W") shouldBe other
        }

        test("Open Library is asked when Wire fails or is still loading") {
            for (status in listOf(HttpStatusCode.Accepted, HttpStatusCode.InternalServerError)) {
                failure = status
                createCatalog().getAuthor("OL7A") shouldBe null
                catalog.findBook("The Sand Planet", "Ann Writer", "9780441013593") shouldBe other
            }
            coVerify(exactly = 2) { openLibrary.getAuthor("OL7A") }
        }

        test("a book that Wire is still loading isn't missing when Open Library doesn't know it") {
            coEvery { openLibrary.findBook(any(), any(), any()) } returns null
            coEvery { openLibrary.getBook(any()) } returns null
            failure = HttpStatusCode.Accepted
            shouldThrow<BookNotReadyException> { catalog.findBook("The Sand Planet", "Ann Writer", "9780441013593") }
            shouldThrow<BookNotReadyException> { catalog.getBook("OL100W") }
            failure = null
            answers.clear()
            catalog.getBook("OL100W") shouldBe null
        }

        test("authors are not asked for after a book had no answer") {
            failure = HttpStatusCode.Accepted
            val slow = createCatalog()
            slow.getBook("OL100W") shouldBe other
            failure = null
            slow.getAuthor("OL7A") shouldBe null
            slow.getBook("OL100W") shouldBe found
        }

        test("only Open Library is asked until the other one is turned on") {
            coEvery { settings.getBoolean(ASK_WIRE_FOR_BOOKS_SETTING, any()) } returns false
            catalog.findBook("The Sand Planet", "Ann Writer", "9780441013593") shouldBe other
            catalog.getBook("OL100W") shouldBe other
            createCatalog().getAuthor("OL7A") shouldBe null
        }

        test("a search asks Open Library when Wire finds nothing") {
            val match = OpenLibraryMatch("OL9W", "Other", emptyList(), null, null)
            coEvery { openLibrary.search(any(), any()) } returns listOf(match)
            catalog.search("The Sand Planet", "").map { it.workId } shouldBe listOf("OL100W")
            answers["/book/search"] = """{"results": [{"key": "librivox-52", "title": "The Sand Planet"}]}"""
            catalog.search("The Sand Planet", "") shouldBe listOf(match)
        }
    })
