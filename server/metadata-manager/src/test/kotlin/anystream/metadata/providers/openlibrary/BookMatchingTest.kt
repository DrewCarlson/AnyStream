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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

class BookMatchingTest :
    FunSpec({
        test("titles are compared without articles, marks and one missing subtitle") {
            isSameTitle("The Hobbit", "Hobbit") shouldBe true
            isSameTitle("Les Misérables", "Les miserables") shouldBe true
            isSameTitle("Dune (Dune Chronicles, Book 1)", "Dune") shouldBe true
            isSameTitle("Frankenstein", "Frankenstein: Or, the Modern Prometheus") shouldBe true
            isSameTitle("Dune", "Dune Messiah") shouldBe false
            isSameTitle("Saga: One", "Saga: Two") shouldBe false
            isSameTitle("???", "!!!") shouldBe false
        }

        test("authors are compared by their last name and an initial") {
            isSameAuthor("J.R.R. Tolkien", "John Ronald Reuel Tolkien") shouldBe true
            isSameAuthor("Tolkien, J. R. R.", "J.R.R. Tolkien") shouldBe true
            isSameAuthor("Terry Pratchett, Neil Gaiman", "Neil Gaiman") shouldBe true
            isSameAuthor("Homer", "Homer") shouldBe true
            isSameAuthor("Frank Herbert", "Brian Herbert") shouldBe false
            isSameAuthor("", "Frank Herbert") shouldBe false
        }

        test("the work with the most editions is taken, but no other book of the author") {
            val dune = FoundWork("/works/OL1W", "Dune", listOf("Frank Herbert"), editionCount = 100)
            val found = listOf(
                dune.copy(key = "/works/OL2W", editionCount = 2),
                dune,
                dune.copy(key = "/works/OL3W", title = "Dune: Illustrated", editionCount = 500),
                dune.copy(key = "/works/OL4W", authors = listOf("Somebody Else"), editionCount = 900),
            )
            found.findMatch("Dune", "Frank Herbert") shouldBe dune
            found.findMatch("Dune Messiah", "Frank Herbert") shouldBe null
        }

        test("texts lose their links and what follows a line") {
            val text = Json.parseToJsonElement(
                """{"value": "A [planet](https://example.com) of sand. ([source][1])\r\n\r\n----------\r\nSee also"}""",
            )
            text.toPlainText() shouldBe "A planet of sand."
            Json.parseToJsonElement("\"Plain\"").toPlainText() shouldBe "Plain"
            null.toPlainText() shouldBe null
        }

        test("only subjects that name a genre are used") {
            listOf(
                "Fiction, science fiction, general",
                "science fiction",
                "Science Fiction",
                "Accessible book",
                "nyt:mass-market=2020-01-01",
                "Dune (Imaginary place)",
                "Classics",
            ).toGenres() shouldBe listOf("Science fiction", "Classics")
        }

        test("the year is found in every kind of date") {
            "August 1965".findYear() shouldBe 1965
            "2005-08-02".findYear() shouldBe 2005
            "unknown".findYear() shouldBe null
        }
    })
