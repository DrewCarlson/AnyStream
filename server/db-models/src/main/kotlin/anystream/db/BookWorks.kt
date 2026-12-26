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
package anystream.db

import anystream.db.tables.references.BOOK_DETAILS
import anystream.db.tables.references.METADATA
import anystream.db.util.awaitInto
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import kotlin.time.Instant

private val NO_WORD = Regex("[^\\p{L}\\p{N}]+")

/** Whether one of the names in a text like `Terry Pratchett, Neil Gaiman` is [name]. */
internal fun String.hasAuthor(name: String): Boolean = ", $this, ".contains(", $name, ", ignoreCase = true)

/** The audiobook of an ebook, or the other way around: the same work, or the same title by the same author. */
internal suspend fun DSLContext.findOtherEdition(
    bookId: MetadataId,
    type: MediaType,
    access: ContentAccess,
): MetadataId? {
    val own = BOOK_DETAILS.`as`("own_details")
    val sameWork = select(METADATA.ID)
        .from(METADATA)
        .join(BOOK_DETAILS)
        .on(BOOK_DETAILS.METADATA_ID.eq(METADATA.ID))
        .where(
            METADATA.MEDIA_TYPE.eq(type),
            BOOK_DETAILS.WORK_ID.eq(select(own.WORK_ID).from(own).where(own.METADATA_ID.eq(bookId))),
            hasTitleFile(access),
        ).orderBy(METADATA.CREATED_AT)
        .limit(1)
        .awaitInto<MetadataId>()
        .firstOrNull()
    if (sameWork != null) return sameWork
    val (title, authors) = select(METADATA.TITLE, METADATA.ORIGINAL_TITLE)
        .from(METADATA)
        .where(METADATA.ID.eq(bookId))
        .fetchAsync()
        .await()
        .firstOrNull() ?: return null
    if (title == null || authors.isNullOrBlank()) return null
    return select(METADATA.ID, METADATA.ORIGINAL_TITLE)
        .from(METADATA)
        .where(METADATA.MEDIA_TYPE.eq(type), METADATA.TITLE.equalIgnoreCase(title), hasTitleFile(access))
        .orderBy(METADATA.CREATED_AT)
        .fetchAsync()
        .await()
        .firstOrNull { (_, others) -> others != null && isSameAuthor(authors, others) }
        ?.value1()
}

/** One of them can have more authors, and names are also written like `Pratchett, Terry`. */
internal fun isSameAuthor(
    first: String,
    second: String,
): Boolean {
    val words = listOf(first, second).map { names ->
        names
            .toSortText()
            .split(NO_WORD)
            .filter(String::isNotEmpty)
            .toSet()
    }
    val (fewer, more) = words.sortedBy { it.size }
    return fewer.isNotEmpty() && more.containsAll(fewer)
}

/** A book of a series, for [findNextInSeries]. */
internal class SeriesBook<T>(
    val book: T,
    val series: String,
    val number: String?,
    /** When the user was in it, null when they haven't started it. */
    val openedAt: Instant?,
    val isFinished: Boolean,
)

/** What follows in each series after the book that was finished last, with the time of that. Nothing while another one is open. */
internal fun <T> findNextInSeries(books: List<SeriesBook<T>>): List<Pair<T, Instant>> =
    books.groupBy { it.series }.mapNotNull { (_, series) ->
        val last = series.filter { it.openedAt != null }.maxByOrNull { it.openedAt!! } ?: return@mapNotNull null
        val lastNumber = last.number?.toDoubleOrNull()
        if (lastNumber == null || series.any { it.openedAt != null && !it.isFinished }) return@mapNotNull null
        val next = series
            .filter { it.openedAt == null }
            .mapNotNull { book -> book.number?.toDoubleOrNull()?.let { it to book.book } }
            .filter { (number) -> number > lastNumber }
            .minByOrNull { (number) -> number }
        next?.let { it.second to last.openedAt!! }
    }
