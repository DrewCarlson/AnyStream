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
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobooksResponse
import anystream.models.asFriendlyString
import anystream.models.languageName
import anystream.presentation.books.bookFacts
import anystream.presentation.books.bookLabel
import anystream.presentation.library.isDescending
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

enum class AudiobookView(
    val label: String,
) {
    BOOKS("Books"),
    AUTHORS("Authors"),
    SERIES("Series"),
}

/** What of a library is listed. */
data class AudiobookSelection(
    val view: AudiobookView = AudiobookView.BOOKS,
    /** For [AudiobookView.BOOKS]. */
    val query: LibraryQuery = LibraryQuery(),
)

/** The books of an author or a series, which have no page of their own on the server. */
data class AudiobookGroupKey(
    val libraryId: LibraryId,
    val name: String,
    val isSeries: Boolean,
)

data class AudiobookGroup(
    val name: String,
    val books: List<Audiobook>,
)

private val ADDED_WITHIN = listOf(7, 30, 90, 365)

private val BY_TITLE = compareBy(String.CASE_INSENSITIVE_ORDER, Audiobook::title)

/** Parts like 2.5 belong between two others, books without a number come last. */
private val BY_PART = compareBy<Audiobook> { it.seriesPart?.toDoubleOrNull() ?: Double.MAX_VALUE }
    .thenBy { it.year ?: Int.MAX_VALUE }
    .then(BY_TITLE)

val Audiobook.authorNames: String get() = authors.joinToString()

/** Like "The Expanse, part 2". */
val Audiobook.seriesLabel: String?
    get() = series?.let { name -> seriesPart?.let { "$name, part $it" } ?: name }

/** Null for books that weren't started or are finished. */
val Audiobook.playedShare: Float?
    get() = progress?.takeIf { !it.isFinished && duration.isPositive() }?.let { (it.position / duration).toFloat().coerceIn(0f, 1f) }

/** For screen readers, null when there is nothing to tell. */
val Audiobook.progressLabel: String?
    get() = if (progress?.isFinished == true) "Finished" else playedShare?.let { "${(it * 100).roundToInt()}% played" }

val LibrarySort.audiobookLabel: String
    get() = if (this == LibrarySort.LAST_WATCHED) "Last played" else bookLabel

/** What the books can be filtered by. The whole library is loaded, so this needs no server. */
fun AudiobooksResponse.filters(now: Instant = Clock.System.now()): LibraryFilters =
    LibraryFilters(
        genres = books.flatMap(Audiobook::genres).distinctBy(Genre::id).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Genre::name)),
        decades = books.mapNotNull { it.year?.decade }.distinct().sortedDescending(),
        addedWithin = ADDED_WITHIN.filter { days -> books.any { it.addedAt >= now - days.days } },
        hasCollections = hasFilters,
        audioLanguages = books.mapNotNull(Audiobook::language).distinct().sortedBy(::languageName),
        hasMoreFilters = true,
    )

/** The books that [query] asks for, in its order. */
fun List<Audiobook>.matching(
    query: LibraryQuery,
    now: Instant = Clock.System.now(),
): List<Audiobook> = filter { it.fits(query, now) }.sortedWith(query.order())

private fun Audiobook.fits(
    query: LibraryQuery,
    now: Instant,
): Boolean {
    val isFinished = progress?.isFinished == true
    val isStarted = progress != null && !isFinished
    return query.genre.let { genre -> genre == null || genres.any { it.id == genre } } &&
        (query.decade == null || year?.decade == query.decade) &&
        (query.audioLanguage == null || language == query.audioLanguage) &&
        (query.watched == null || isFinished == query.watched) &&
        (query.isStarted == null || isStarted == query.isStarted) &&
        query.addedWithin.let { it == null || addedAt >= now - it.days }
}

/** Books without the value come last in both directions. */
private fun LibraryQuery.order(): Comparator<Audiobook> {
    fun <T : Comparable<T>> by(value: (Audiobook) -> T?): Comparator<Audiobook> {
        val order = Comparator<Audiobook> { a, b -> compareValues(value(a), value(b)) }
        return compareBy<Audiobook> { value(it) == null }.then(if (isDescending) order.reversed() else order).then(BY_TITLE)
    }
    return when (sort) {
        LibrarySort.ARTIST -> by { it.authorNames.lowercase().ifEmpty { null } }
        LibrarySort.ADDED -> by(Audiobook::addedAt)
        LibrarySort.RELEASED -> by(Audiobook::year)
        LibrarySort.MY_RATING -> by(Audiobook::userRating)
        LibrarySort.LAST_WATCHED -> by { it.progress?.updatedAt }
        else -> if (isDescending) BY_TITLE.reversed() else BY_TITLE
    }
}

private val Int.decade: Int get() = this / 10 * 10

/** A book of several authors is listed under each of them. */
fun List<Audiobook>.byAuthor(): List<AudiobookGroup> =
    toGroups(Audiobook::authors, compareBy<Audiobook, String>(String.CASE_INSENSITIVE_ORDER) { it.series.orEmpty() }.then(BY_PART))

fun List<Audiobook>.bySeries(): List<AudiobookGroup> = toGroups({ listOfNotNull(it.series) }, BY_PART)

/** Null when it has no books anymore. */
fun List<Audiobook>.find(key: AudiobookGroupKey): AudiobookGroup? =
    (if (key.isSeries) bySeries() else byAuthor()).firstOrNull { it.name == key.name }

private fun List<Audiobook>.toGroups(
    names: (Audiobook) -> List<String>,
    order: Comparator<Audiobook>,
): List<AudiobookGroup> =
    flatMap { book -> names(book).map { it to book } }
        .groupBy({ it.first }, { it.second })
        .map { (name, books) -> AudiobookGroup(name, books.sortedWith(order)) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, AudiobookGroup::name))

fun bookCountLabel(count: Int): String = if (count == 1) "1 book" else "$count books"

/** For the same marks as on the posters of movies. */
val Audiobook.mediaState: UserMediaState?
    get() = progress?.run { UserMediaState(watchedAt = updatedAt.takeIf { isFinished }, progress = playedShare) }

/** What a page tells besides the [summary], like the publisher. */
fun AudiobookResponse.facts(): List<Pair<String, String>> = bookFacts(publisher, language, isbn)

fun AudiobookResponse.summary(): String =
    listOfNotNull(
        book.year?.toString(),
        book.duration.asFriendlyString().ifBlank { null },
        genres.joinToString().ifEmpty { null },
    ).joinToString(" · ")
