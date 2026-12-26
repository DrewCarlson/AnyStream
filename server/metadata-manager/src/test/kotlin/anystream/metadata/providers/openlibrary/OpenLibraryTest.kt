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
package anystream.metadata.providers.openlibrary

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

private const val WORK = """{
    "key": "/works/OL100W",
    "title": "The Sand Planet",
    "description": {"type": "/type/text", "value": "A story about sand."},
    "subjects": ["Science fiction", "Protected DAISY"],
    "covers": [-1, 42],
    "authors": [{"type": {"key": "/type/author_role"}, "author": {"key": "/authors/OL7A"}}],
    "first_publish_date": "August 1965"
}"""

private const val SEARCH = """{
    "numFound": 2,
    "docs": [
        {"key": "/works/OL200W", "title": "Children of the Sand Planet", "author_name": ["Ann Writer"], "edition_count": 90},
        {
            "key": "/works/OL100W",
            "title": "The Sand Planet",
            "author_key": ["OL7A"],
            "author_name": ["Ann Writer"],
            "first_publish_year": 1964,
            "cover_i": 43,
            "edition_count": 12
        }
    ]
}"""

private const val EDITION = """{
    "key": "/books/OL300M",
    "title": "The sand planet",
    "publish_date": "2005",
    "covers": [44],
    "works": [{"key": "/works/OL100W"}]
}"""

private const val AUTHOR = """{
    "key": "/authors/OL7A",
    "name": "Ann Writer",
    "bio": "She wrote about sand.",
    "photos": [9]
}"""

class OpenLibraryTest :
    FunSpec({
        val answers = mutableMapOf<String, String>()
        val requests = mutableListOf<HttpRequestData>()

        fun openLibrary(interval: Duration = Duration.ZERO): OpenLibrary {
            val engine = MockEngine { request ->
                requests += request
                val answer = answers[request.url.encodedPath]
                if (answer == null) respond("{}", HttpStatusCode.NotFound) else respond(answer)
            }
            return OpenLibrary(HttpClient(engine), interval)
        }

        beforeTest {
            requests.clear()
            answers.clear()
            answers["/works/OL100W.json"] = WORK
            answers["/search.json"] = SEARCH
            answers["/isbn/9780441013593.json"] = EDITION
            answers["/authors/OL7A.json"] = AUTHOR
        }

        test("a book is found by its ISBN") {
            openLibrary().findBook("Another title", "", "9780441013593") shouldBe OpenLibraryBook(
                workId = "OL100W",
                description = "A story about sand.",
                genres = listOf("Science fiction"),
                year = 1965,
                coverId = 44,
                authorIds = listOf("OL7A"),
            )
            requests.none { it.url.encodedPath == "/search.json" } shouldBe true
        }

        test("a book without a known ISBN is found by its names") {
            val book = openLibrary().findBook("Sand Planet: A Novel", "Writer, Ann", "9780306406157").shouldNotBeNull()
            book.workId shouldBe "OL100W"
            book.year shouldBe 1964
            book.coverId shouldBe 43
            requests.last { it.url.encodedPath == "/search.json" }.url.parameters["title"] shouldBe "Sand Planet"
        }

        test("other books and books without an author are left alone") {
            openLibrary().findBook("Sand", "Ann Writer", null) shouldBe null
            openLibrary().findBook("The Sand Planet", "Bob Writer", null) shouldBe null
            requests.clear()
            openLibrary().findBook("The Sand Planet", "", null) shouldBe null
            requests shouldBe emptyList()
        }

        test("a work has the covers of its editions with their languages") {
            answers["/works/OL100W/editions.json"] = """{"entries": [
                {"title": "Der Sandplanet", "covers": [50, -1], "languages": [{"key": "/languages/ger"}]},
                {"title": "The Sand Planet", "covers": [42], "languages": [{"key": "/languages/eng"}]},
                {"title": "Sand"}
            ]}"""
            openLibrary().findCovers("OL100W") shouldBe listOf(OpenLibraryCover(42, "eng"), OpenLibraryCover(50, "ger"))
            openLibrary().findCovers("OL404W") shouldBe emptyList()
        }

        test("merged works and authors lead to the other one") {
            answers["/works/OL1W.json"] = """{"type": {"key": "/type/redirect"}, "location": "/works/OL100W"}"""
            answers["/authors/OL1A.json"] = """{"type": {"key": "/type/redirect"}, "location": "/authors/OL7A"}"""
            openLibrary().getBook("OL1W")?.workId shouldBe "OL100W"
            openLibrary().getAuthor("OL1A") shouldBe OpenLibraryAuthor("Ann Writer", "She wrote about sand.", 9)
            openLibrary().getAuthor("OL2A") shouldBe null
        }

        test("a failing server is no missing book") {
            val failing = OpenLibrary(HttpClient(MockEngine { respond("", HttpStatusCode.ServiceUnavailable) }), Duration.ZERO)
            shouldThrow<IOException> { failing.getBook("OL100W") }
            failing.loadCover(1) shouldBe null
        }

        test("requests wait for each other and only name the program") {
            val library = openLibrary(interval = 100.milliseconds)
            measureTime { repeat(3) { library.getBook("OL100W") } } shouldBeGreaterThanOrEqualTo 200.milliseconds
            requests.map { it.headers[HttpHeaders.UserAgent] }.distinct() shouldBe listOf("AnyStream")
            library.loadCover(42)
            requests.map { it.url.toString() } shouldContain "https://covers.openlibrary.org/b/id/42-L.jpg?default=false"
        }

        test("a search lists what could be meant") {
            openLibrary().search("The Sand Planet", "") shouldBe listOf(
                OpenLibraryMatch("OL200W", "Children of the Sand Planet", listOf("Ann Writer"), null, null),
                OpenLibraryMatch("OL100W", "The Sand Planet", listOf("Ann Writer"), 1964, 43),
            )
            requests.single().url.parameters["author"] shouldBe null
        }
    })
