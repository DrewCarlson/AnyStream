/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MetadataId
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.text.Normalizer
import kotlin.time.Duration
import kotlin.time.Instant

private const val OTHER_LETTER = "#"
private val ACCENTS = Regex("\\p{M}+")

/** The part of a title that a library is sorted and filtered by, so that only the requested page is read completely. */
class LibraryTitle(
    val id: MetadataId,
    title: String,
    val releasedAt: Instant?,
    val addedAt: Instant,
    val runtime: Duration?,
    val rating: Int?,
    val contentRating: String?,
    val userRating: Int?,
    /** Only of albums and books. */
    artist: String? = null,
    /** By the user, only known when it is the order. */
    val watchedAt: Instant? = null,
    /** When the newest episode arrived, only known when it is the order. */
    val episodeAddedAt: Instant? = null,
) {
    val sortTitle: String = title.toSortText()
    val sortArtist: String? = artist?.toSortText()

    val decade: Int? = releasedAt?.run { toLocalDateTime(TimeZone.UTC).year / 10 * 10 }

    /** What the title is listed under, `#` for digits, signs and scripts without letters. */
    val letter: String
        get() {
            if (sortTitle.isEmpty()) return OTHER_LETTER
            val first = sortTitle.codePointAt(0)
            val isLetter = Character.isLetter(first) && !Character.isIdeographic(first)
            return if (isLetter) Character.toString(Character.toUpperCase(first)) else OTHER_LETTER
        }
}

/** SQLite only ignores the case of ASCII letters and puts accented ones after Z. */
internal fun String.toSortText(): String = Normalizer.normalize(trim(), Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()

/** Titles without the wanted value come last in both directions, equal ones are sorted by title. */
internal fun LibraryQuery.comparator(): Comparator<LibraryTitle> {
    val byTitle = compareBy(LibraryTitle::sortTitle, LibraryTitle::releasedAt, { it.id.value })
    return when (sort) {
        LibrarySort.TITLE -> if (descending == true) compareByDescending(LibraryTitle::sortTitle).then(byTitle) else byTitle
        LibrarySort.ADDED -> by(LibraryTitle::addedAt).then(byTitle)
        LibrarySort.RELEASED -> by(LibraryTitle::releasedAt).then(byTitle)
        LibrarySort.RATING -> by { title -> title.rating?.takeIf { it > 0 } }.then(byTitle)
        LibrarySort.RUNTIME -> by { title -> title.runtime?.takeIf(Duration::isPositive) }.then(byTitle)
        LibrarySort.MY_RATING -> by(LibraryTitle::userRating).then(byTitle)
        LibrarySort.LAST_WATCHED -> by(LibraryTitle::watchedAt).then(byTitle)
        LibrarySort.EPISODE_ADDED -> by(LibraryTitle::episodeAddedAt).then(byTitle)
        LibrarySort.ARTIST -> byArtist().then(compareBy(LibraryTitle::releasedAt)).then(byTitle)
    }
}

private fun LibraryQuery.byArtist(): Comparator<LibraryTitle> =
    compareBy(nullsLast(if (descending == true) reverseOrder() else naturalOrder()), LibraryTitle::sortArtist)

private fun <T : Comparable<T>> LibraryQuery.by(value: (LibraryTitle) -> T?): Comparator<LibraryTitle> =
    compareBy(nullsLast(if (descending == false) naturalOrder() else reverseOrder()), value)
