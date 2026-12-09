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
package anystream.audiobook

import anystream.db.AudiobookFile
import anystream.db.AudiobookTags
import anystream.models.MediaLinkId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class AudiobookNamesTest :
    FunSpec({
        test("untagged files are named by their folders") {
            fun parse(path: String): String {
                val parts = path.split('/')
                val file = parts.last()
                return parseBookNames(parts.dropLast(1), file.substringBeforeLast('.'), isWholeBook(file.substringAfterLast('.'))).run {
                    listOf(authors.joinToString(), series, seriesPart, title, year, narrators.joinToString(), chapter)
                        .joinToString("|") { it?.toString()?.ifEmpty { null } ?: "-" }
                }
            }
            parse("Terry Pratchett/Discworld/2 - The Light Fantastic (1986) {Nigel Planer}/CD 1/01 - The Start.mp3") shouldBe
                "Terry Pratchett|Discworld|2|The Light Fantastic|1986|Nigel Planer|The Start"
            parse("Frank Herbert/Dune (Unabridged)/02 Muad'Dib.mp3") shouldBe "Frank Herbert|-|-|Dune|-|-|Muad'Dib"
            parse("Frank Herbert - Dune/01.mp3") shouldBe "Frank Herbert|-|-|Dune|-|-|01"
            parse("Andy Weir/The Martian.m4b") shouldBe "Andy Weir|-|-|The Martian|-|-|-"
            parse("Andy Weir/Artemis (2017)/Artemis.m4b") shouldBe "Andy Weir|-|-|Artemis|2017|-|Artemis"
            parse("Dune.m4b") shouldBe "-|-|-|Dune|-|-|-"
        }

        test("only folders for parts of a book are skipped") {
            listOf("CD 1", "disc2", "Part 2 of 3", "Teil 1").forEach { isPartFolder(it) shouldBe true }
            listOf("Discworld", "Partials", "1984").forEach { isPartFolder(it) shouldBe false }
        }

        test("several names are told apart, but not a name that starts with the last one") {
            splitNames("Terry Pratchett & Neil Gaiman") shouldBe listOf("Terry Pratchett", "Neil Gaiman")
            splitNames("James Corey, Ty Franck; James Corey") shouldBe listOf("James Corey", "Ty Franck")
            splitNames("Pratchett, Terry") shouldBe listOf("Pratchett, Terry")
        }

        test("tags are more reliable than names") {
            val names = BookNames(title = "Folder", authors = listOf("Someone"), series = "Other", seriesPart = "9", year = 1999)
            val tags = mapOf(
                "album" to "Leviathan Wakes (Unabridged)",
                "artist" to "James S. A. Corey",
                "composer" to "Jefferson Mays",
                "grouping" to "The Expanse, Book 1",
                "date" to "2011",
                "genre" to "Audiobook; Science Fiction",
                "description" to "Humanity has colonized the solar system.",
            )
            completeBook(tags, names, isWholeBook = true) shouldBe AudiobookTags(
                title = "Leviathan Wakes",
                authors = listOf("James S. A. Corey"),
                narrators = listOf("Jefferson Mays"),
                series = "The Expanse",
                seriesPart = "1",
                year = 2011,
                description = "Humanity has colonized the solar system.",
                genres = listOf("Science Fiction"),
            )
            completeBook(emptyMap(), names, isWholeBook = true) shouldBe
                AudiobookTags("Folder", listOf("Someone"), series = "Other", seriesPart = "9", year = 1999)
        }

        test("a composer who is the author narrates nothing") {
            val tags = mapOf("artist" to "A B", "composer" to "a b")
            completeBook(tags, BookNames("Title"), isWholeBook = false).narrators shouldBe emptyList()
        }

        test("files follow each other by their numbers, or else by their names") {
            fun file(
                path: String,
                number: Int? = null,
                disc: Int? = null,
            ) = AudiobookFile(MediaLinkId(path), path, AudiobookTags("Title", number = number, disc = disc))

            fun List<AudiobookFile>.paths() = inOrder().map { it.path }
            listOf(file("Chapter 10"), file("chapter 9"), file("Chapter 1")).paths() shouldBe listOf("Chapter 1", "chapter 9", "Chapter 10")
            listOf(file("a", 2, 1), file("b", 1, 1), file("c", 1, 2)).paths() shouldBe listOf("b", "a", "c")
            // Every CD starts with the same number.
            listOf(file("CD 2/1", 1), file("CD 1/2", 2), file("CD 1/1", 1)).paths() shouldBe listOf("CD 1/1", "CD 1/2", "CD 2/1")
        }
    })
