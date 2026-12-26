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
package anystream.util

import anystream.models.LibraryId
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookSelection
import anystream.presentation.audiobook.AudiobookView
import io.ktor.http.formUrlEncode
import io.ktor.http.parseQueryString

internal fun audiobookAddress(
    libraryId: LibraryId,
    selection: AudiobookSelection,
): String {
    val view = selection.view.takeIf { it != AudiobookView.BOOKS }?.let { "view=${it.name.lowercase()}" }
    val query = selection.query
        .toAddressQuery()
        .removePrefix("?")
        .ifEmpty { null }
    return "/library/$libraryId" + listOfNotNull(view, query).joinToString("&", prefix = "?").takeIf { it != "?" }.orEmpty()
}

internal fun audiobookAddress(group: AudiobookGroupKey): String =
    "/library/${group.libraryId}?" + listOf((if (group.isSeries) "series" else "author") to group.name).formUrlEncode()

/** Anything unknown is ignored, addresses are edited and shared. */
internal fun parseAudiobookSelection(address: String): AudiobookSelection {
    val parameters = parseQueryString(address.substringAfter('?', ""))
    return AudiobookSelection(
        view = AudiobookView.entries.firstOrNull { it.name.equals(parameters["view"], ignoreCase = true) } ?: AudiobookView.BOOKS,
        query = parseLibraryQuery(address),
    )
}

/** Everything of an author, from all libraries. */
internal fun authorUrl(name: String): String = "/author?" + listOf("name" to name).formUrlEncode()

internal fun authorName(address: String): String? = parseQueryString(address.substringAfter('?', ""))["name"]?.takeIf(String::isNotBlank)

/** Null for all books. */
internal fun parseAudiobookGroup(
    libraryId: LibraryId,
    address: String,
): AudiobookGroupKey? {
    val parameters = parseQueryString(address.substringAfter('?', ""))
    return parameters["author"]?.let { AudiobookGroupKey(libraryId, it, isSeries = false) }
        ?: parameters["series"]?.let { AudiobookGroupKey(libraryId, it, isSeries = true) }
}
