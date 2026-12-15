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
package anystream.util

import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.TagId
import anystream.models.VideoResolution
import io.ktor.http.formUrlEncode
import io.ktor.http.parseQueryString

/** The query part of an address, empty for the usual order and all titles. */
internal fun LibraryQuery.toAddressQuery(): String {
    val parameters = listOfNotNull(
        sort.takeIf { it != LibrarySort.TITLE }?.let { "sort" to it.name.lowercase() },
        descending?.let { "descending" to it.toString() },
        genre?.let { "genre" to it.value },
        decade?.let { "decade" to it.toString() },
        contentRating?.let { "contentRating" to it },
        watched?.let { "watched" to it.toString() },
        minRating?.let { "minRating" to it.toString() },
        resolution?.let { "resolution" to it.name.lowercase() },
        addedWithin?.let { "addedWithin" to it.toString() },
        isStarted?.let { "isStarted" to it.toString() },
        isHdr?.let { "isHdr" to it.toString() },
        audioLanguage?.let { "audioLanguage" to it },
    )
    return if (parameters.isEmpty()) "" else "?" + parameters.formUrlEncode()
}

/** Anything unknown is ignored, addresses are edited and shared. */
internal fun parseLibraryQuery(address: String): LibraryQuery {
    val parameters = parseQueryString(address.substringAfter('?', ""))
    return LibraryQuery(
        sort = LibrarySort.entries.firstOrNull { it.name.equals(parameters["sort"], ignoreCase = true) } ?: LibrarySort.TITLE,
        descending = parameters["descending"]?.toBooleanStrictOrNull(),
        genre = parameters["genre"]?.takeIf(String::isNotBlank)?.let(::TagId),
        decade = parameters["decade"]?.toIntOrNull(),
        contentRating = parameters["contentRating"]?.takeIf(String::isNotBlank),
        watched = parameters["watched"]?.toBooleanStrictOrNull(),
        minRating = parameters["minRating"]?.toIntOrNull(),
        resolution = VideoResolution.entries.firstOrNull { it.name.equals(parameters["resolution"], ignoreCase = true) },
        addedWithin = parameters["addedWithin"]?.toIntOrNull(),
        isStarted = parameters["isStarted"]?.toBooleanStrictOrNull(),
        isHdr = parameters["isHdr"]?.toBooleanStrictOrNull(),
        audioLanguage = parameters["audioLanguage"]?.takeIf(String::isNotBlank),
    )
}

/** Music can also be listed by artist. */
internal fun showsArtists(address: String): Boolean = parseQueryString(address.substringAfter('?', ""))["view"] == ARTISTS

internal const val ARTISTS = "artists"

/** Books can also be listed by series, or only those of one. */
internal fun showsSeries(address: String): Boolean = parseQueryString(address.substringAfter('?', ""))["view"] == SERIES

internal fun seriesName(address: String): String? = parseQueryString(address.substringAfter('?', ""))["series"]?.takeIf(String::isNotBlank)

internal fun seriesUrl(
    libraryId: LibraryId,
    name: String,
): String = "/library/$libraryId?" + listOf("series" to name).formUrlEncode()

internal const val SERIES = "series"

internal val LibraryQuery.isFiltered: Boolean
    get() = this != withoutFilters()

internal fun LibraryQuery.withoutFilters(): LibraryQuery = LibraryQuery(sort, descending)

internal val LibraryQuery.isDescending: Boolean
    get() = descending ?: (sort != LibrarySort.TITLE && sort != LibrarySort.ARTIST)
