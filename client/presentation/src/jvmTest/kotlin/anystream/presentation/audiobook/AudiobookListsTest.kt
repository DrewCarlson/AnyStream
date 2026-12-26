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
package anystream.presentation.audiobook

import anystream.models.Genre
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobooksResponse
import anystream.models.languageName
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private fun time(day: Int) = Instant.parse("2026-01-0${day}T00:00:00Z")

private fun book(
    title: String,
    author: String = "Author",
    series: String? = null,
    part: String? = null,
    progress: AudiobookProgress? = null,
) = Audiobook(
    id = MetadataId(title),
    title = title,
    authors = author.split('&'),
    series = series,
    seriesPart = part,
    duration = 100.minutes,
    addedAt = time(1),
    progress = progress,
)

class AudiobookListsTest :
    FunSpec({
        test("the books of a series are in its order") {
            val books = listOf(
                book("Ten", series = "Series", part = "10"),
                book("Extra", series = "Series"),
                book("Two and a half", series = "Series", part = "2.5"),
                book("Two", series = "Series", part = "2"),
                book("Single"),
            )
            val series = books.bySeries().single()
            series.name shouldBe "Series"
            series.books.map { it.title } shouldBe listOf("Two", "Two and a half", "Ten", "Extra")
            books.find(AudiobookGroupKey(LibraryId("a"), "Series", isSeries = true)) shouldBe series
            books.find(AudiobookGroupKey(LibraryId("a"), "Series", isSeries = false)) shouldBe null
        }

        test("a book is listed under each of its authors") {
            val groups = listOf(book("Good Omens", "Terry&Neil"), book("Mort", "Terry")).byAuthor()
            groups.map { it.name to it.books.size } shouldBe listOf("Neil" to 1, "Terry" to 2)
        }

        test("books are sorted by what was played last") {
            val books = listOf(
                book("Never"),
                book("Old", progress = AudiobookProgress(5.minutes, time(2))),
                book("New", progress = AudiobookProgress(5.minutes, time(3))),
            )
            books.matching(LibraryQuery(LibrarySort.LAST_WATCHED)).map { it.title } shouldBe listOf("New", "Old", "Never")
            books.matching(LibraryQuery()).map { it.title } shouldBe listOf("Never", "New", "Old")
        }

        test("books are filtered by what is known about them") {
            val books = listOf(
                book("Old").copy(year = 1954, language = "eng", genres = listOf(Genre(TagId("f"), "Fantasy", tmdbId = null))),
                book("New", progress = AudiobookProgress(5.minutes, time(3))).copy(year = 2021, language = "deu"),
                book("Done", progress = AudiobookProgress(5.minutes, time(3), isFinished = true)).copy(year = 2025),
            )

            fun titles(query: LibraryQuery) = books.matching(query, now = time(9)).map { it.title }
            titles(LibraryQuery(genre = TagId("f"))) shouldBe listOf("Old")
            titles(LibraryQuery(decade = 2020)) shouldBe listOf("Done", "New")
            titles(LibraryQuery(audioLanguage = "deu")) shouldBe listOf("New")
            titles(LibraryQuery(watched = true)) shouldBe listOf("Done")
            titles(LibraryQuery(watched = false)) shouldBe listOf("New", "Old")
            titles(LibraryQuery(isStarted = true)) shouldBe listOf("New")
            titles(LibraryQuery(addedWithin = 7)) shouldBe emptyList()

            val filters = AudiobooksResponse(books, hasFilters = true).filters(now = time(9))
            filters.genres.map { it.name } shouldBe listOf("Fantasy")
            filters.decades shouldBe listOf(2020, 1950)
            filters.audioLanguages shouldBe listOf("eng", "deu").sortedBy(::languageName)
            filters.addedWithin shouldBe listOf(30, 90, 365)
        }

        test("the progress is told until the book is finished") {
            book("a").progressLabel shouldBe null
            book("a", progress = AudiobookProgress(25.minutes, time(2))).progressLabel shouldBe "25% played"
            val finished = book("a", progress = AudiobookProgress(100.minutes, time(2), isFinished = true))
            finished.progressLabel shouldBe "Finished"
            finished.mediaState?.watchedAt shouldBe time(2)
            finished.mediaState?.progress shouldBe null
        }
    })
