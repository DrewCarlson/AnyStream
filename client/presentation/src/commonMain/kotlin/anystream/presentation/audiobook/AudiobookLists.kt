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

import anystream.models.LibraryId
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import anystream.models.asFriendlyString
import kotlin.math.roundToInt
import kotlin.time.Instant

enum class AudiobookView(
    val label: String,
) {
    BOOKS("Books"),
    AUTHORS("Authors"),
    SERIES("Series"),
}

enum class AudiobookSort(
    val label: String,
) {
    TITLE("Title"),
    AUTHOR("Author"),
    ADDED("Recently added"),
    PLAYED("Recently played"),
}

/** What of a library is listed. */
data class AudiobookSelection(
    val view: AudiobookView = AudiobookView.BOOKS,
    /** For [AudiobookView.BOOKS]. */
    val sort: AudiobookSort = AudiobookSort.TITLE,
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

fun List<Audiobook>.sortedBooks(sort: AudiobookSort): List<Audiobook> =
    when (sort) {
        AudiobookSort.TITLE -> sortedWith(BY_TITLE)
        AudiobookSort.AUTHOR -> sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Audiobook::authorNames).then(BY_TITLE))
        AudiobookSort.ADDED -> sortedByDescending(Audiobook::addedAt)
        AudiobookSort.PLAYED -> sortedByDescending { it.progress?.updatedAt ?: Instant.DISTANT_PAST }
    }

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

fun AudiobookResponse.summary(): String =
    listOfNotNull(
        book.year?.toString(),
        book.duration.asFriendlyString().ifBlank { null },
        genres.joinToString().ifEmpty { null },
    ).joinToString(" · ")
