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
package anystream.books

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class BookNamesTest :
    FunSpec({
        test("books are called like their author, series and title") {
            mapOf(
                "An Author - The Title (1999)" to BookTags("The Title", "An Author", year = 1999),
                "Folder/The Title" to BookTags("The Title", "Folder"),
                "The Title/The Title" to BookTags("The Title"),
                "An Author/The Title (12)/The Title - An Author" to BookTags("The Title", "An Author"),
                "An Author/A Series/02 - The Title" to BookTags("The Title", "An Author", "A Series", "2"),
                "An Author/2. The Title" to BookTags("The Title", "An Author"),
                "1984" to BookTags("1984"),
                "2001 - A Space Odyssey" to BookTags("2001 - A Space Odyssey"),
            ).forEach { (path, tags) ->
                withClue(path) { parseBookNames(path.split('/').dropLast(1), path.substringAfterLast('/')) shouldBe tags }
            }
        }

        test("comics are called like their series and number") {
            mapOf(
                "Saga 003 (2012) (Digital)" to BookTags(series = "Saga", number = "3", year = 2012),
                "Saga #10.5" to BookTags(series = "Saga", number = "10.5"),
                "Saga v02" to BookTags(series = "Saga", number = "2"),
                "Saga - Vol. 2" to BookTags(series = "Saga", number = "2"),
                "Saga 03 of 12" to BookTags(series = "Saga", number = "3"),
                "Saga/004" to BookTags(series = "Saga", number = "4"),
                "Saga (2012)/Saga 004" to BookTags(series = "Saga", number = "4", year = 2012),
                "Saga (2012)/Saga 004 (2013)" to BookTags(series = "Saga", number = "4", year = 2013),
                "Saga/04 - The Title" to BookTags("The Title", series = "Saga", number = "4"),
                "Saga 04 - The Title" to BookTags("The Title", series = "Saga", number = "4"),
                "Blade Runner 2049" to BookTags("Blade Runner 2049"),
                "Folder/The Title" to BookTags("The Title"),
            ).forEach { (path, tags) ->
                withClue(path) { parseComicNames(path.split('/').dropLast(1), path.substringAfterLast('/')) shouldBe tags }
            }
        }

        test("numbers are compared by their value") {
            normalizeNumber(" 003 ") shouldBe "3"
            normalizeNumber("1.50") shouldBe "1.5"
            normalizeNumber("100") shouldBe "100"
            listOf("", "one", "-1", "1e400", "1e2147483647", "99999999999").forEach { normalizeNumber(it).shouldBeNull() }
        }

        test("names fill the gaps of the metadata") {
            val names = BookTags("Saga 3", "Names", "Saga", "3", 2012)
            BookTags(title = "Title").complete(names) shouldBe names.copy(title = "Title")
            BookTags(series = "saga").complete(names).number shouldBe "3"
            BookTags(series = "Other").complete(names).number.shouldBeNull()
        }
    })
