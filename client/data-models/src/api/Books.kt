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
package anystream.models.api

import anystream.models.AverageRating
import anystream.models.Genre
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PersonalRating
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** How a file is read, the first one is the best. */
enum class BookFormat(
    val label: String,
) {
    EPUB("EPUB"),
    COMIC("Comic"),
    PDF("PDF"),
}

@Serializable
data class Book(
    val id: MetadataId,
    val title: String,
    val author: String? = null,
    val series: String? = null,
    /** In the [series], as it is written like `1.5`. */
    val number: String? = null,
    val year: Int? = null,
    /** The id of the image, null when there is none. */
    val coverId: MetadataId? = null,
    /** Of the user who asked, null when nothing was read. */
    val progress: ReadingProgress? = null,
    /** When the user finished the book before it, for what they continue with. Null for older servers. */
    val nextSince: Instant? = null,
) {
    /** Commas are between several authors, but also in names like `Pratchett, Terry`. */
    val authors: List<String>
        get() {
            val names = author?.split(", ")?.map(String::trim).orEmpty()
            return if (names.all { ' ' in it }) names else listOfNotNull(author)
        }
}

/** Where a user continues to read. */
@Serializable
data class ReadingProgress(
    /** The page or chapter in the file [mediaLinkId], from 0. */
    val position: Int = 0,
    /** How much of the chapter is read, from 0 to 1. */
    val part: Float = 0f,
    /** How much of the book is read, from 0 to 1. */
    val progress: Float = 0f,
    val isFinished: Boolean = false,
    /** Null when the file is gone. */
    val mediaLinkId: MediaLinkId? = null,
    val updatedAt: Instant? = null,
)

/** The parts of [ReadingProgress] that a reader knows. */
@Serializable
data class SaveReadingProgress(
    val mediaLinkId: MediaLinkId,
    val position: Int,
    val part: Float = 0f,
)

@Serializable
data class MarkBookFinished(
    val isFinished: Boolean,
)

@Serializable
data class BookFile(
    val mediaLinkId: MediaLinkId,
    val format: BookFormat,
    val name: String,
    val sizeBytes: Long? = null,
    /** Pages, or the chapters of an EPUB. 0 when it isn't known. */
    val length: Int = 0,
    /** Read from right to left, like manga. */
    val isRightToLeft: Boolean = false,
    /** Whether it is a MOBI file, which the server shows to readers as an EPUB. */
    val isConverted: Boolean = false,
    /** Whether the server sends each page as a picture. Older servers do that for comics without telling it. */
    val hasPages: Boolean = false,
) {
    /** What users know the file as. */
    val label: String get() = if (isConverted) name.substringAfterLast('.').uppercase() else format.label
}

@Serializable
data class BookSeries(
    val name: String,
    val author: String? = null,
    val bookCount: Int = 0,
    val coverId: MetadataId? = null,
)

@Serializable
data class BooksResponse(
    val books: List<Book>,
    val total: Int,
)

@Serializable
data class BookSeriesResponse(
    val series: List<BookSeries>,
    val total: Int,
)

@Serializable
data class BookResponse(
    val book: Book,
    /** The best one to read comes first. */
    val files: List<BookFile>,
    val description: String = "",
    val genres: List<Genre> = emptyList(),
    val libraryId: LibraryId? = null,
    /** The books of the same series in their order, with this one. */
    val series: List<Book> = emptyList(),
    /** From the internet, empty when nothing was looked up or found. */
    val aboutAuthors: List<BookAuthor> = emptyList(),
    /** The page of the book there. */
    val detailsUrl: String? = null,
    /** Null for servers that don't know ratings of books. */
    val personalRating: PersonalRating? = null,
    /** Of all users, null without any rating and for older servers. */
    val averageRating: AverageRating? = null,
    val publisher: String? = null,
    /** An ISO 639-2/T code. */
    val language: String? = null,
    val isbn: String? = null,
    /** The same work to listen to, null when there is none. */
    val audiobookId: MetadataId? = null,
    /** Other books of the first author that aren't in the [series]. */
    val moreByAuthor: List<Book> = emptyList(),
) {
    /** What to read after this one. */
    val nextInSeries: Book?
        get() = series.dropWhile { it.id != book.id }.drop(1).firstOrNull { it.progress?.isFinished != true }
}

/** Everything by somebody who wrote books. */
@Serializable
data class BookAuthorResponse(
    val name: String,
    /** Null when nothing was looked up or found. */
    val about: BookAuthor? = null,
    val books: List<Book> = emptyList(),
    val audiobooks: List<Audiobook> = emptyList(),
)

/** What a book could be. */
@Serializable
data class BookMatch(
    val workId: String,
    val title: String,
    val authors: List<String> = emptyList(),
    val year: Int? = null,
    /** The address of a small picture. */
    val coverUrl: String? = null,
)

@Serializable
data class BookMatchesResponse(
    val matches: List<BookMatch>,
    /** Of the work that the book has now, null for none. */
    val currentWorkId: String? = null,
)

/** Null for the one that is found without help. */
@Serializable
data class ChooseBookMatchBody(
    val match: BookMatch? = null,
)

@Serializable
data class OpenBookBody(
    /** Null for the file that was read last, or else the best one. */
    val mediaLinkId: MediaLinkId? = null,
)

/**
 * A book to read. The addresses work without a login for some hours, so that they can also be opened by another app.
 */
@Serializable
data class OpenBookResponse(
    val book: Book,
    val file: BookFile,
    /** Of the whole file, to show a PDF or to open it in another app. All addresses are relative to the server. */
    val fileUrl: String,
    /** Of a file whose pages are pictures, without the number of the page, which starts at 0. */
    val pageUrl: String? = null,
    /** Of an EPUB, in the order to read them. */
    val chapters: List<BookChapter> = emptyList(),
    val contents: List<BookContentsEntry> = emptyList(),
)

@Serializable
data class BookChapter(
    val url: String,
    val title: String? = null,
)

/** A line in the table of contents. */
@Serializable
data class BookContentsEntry(
    val title: String,
    val chapter: Int,
    /** The id of the element in the chapter where it starts. */
    val anchor: String? = null,
    /** From 0, how far it belongs below others. */
    val level: Int = 0,
)
