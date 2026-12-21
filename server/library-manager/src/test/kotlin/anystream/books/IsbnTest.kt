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
package anystream.books

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class IsbnTest :
    FunSpec({
        test("numbers are found however they are written") {
            listOf("urn:isbn:9780441013593", "ISBN 978-0-441-01359-3", "isbn:978 0441013593", "ISBN-13: 9780441013593").forEach {
                parseIsbn(it) shouldBe "9780441013593"
            }
            parseIsbn("0-8044-2957-x") shouldBe "080442957X"
        }

        test("other identifiers and wrong numbers are none") {
            listOf(
                "",
                "9780441013594",
                "0441013590",
                "urn:uuid:5a3b1c2d-0000-4000-8000-9780441013593",
                "https://www.gutenberg.org/ebooks/84",
                "X780441013593",
            ).forEach { parseIsbn(it) shouldBe null }
        }
    })
