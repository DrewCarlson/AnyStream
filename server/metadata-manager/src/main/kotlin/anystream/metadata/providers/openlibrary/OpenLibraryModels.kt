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
package anystream.metadata.providers.openlibrary

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
internal data class SearchAnswer(
    val docs: List<FoundWork> = emptyList(),
)

@Serializable
internal data class FoundWork(
    val key: String,
    val title: String = "",
    @SerialName("author_name") val authors: List<String> = emptyList(),
    @SerialName("first_publish_year") val year: Int? = null,
    @SerialName("cover_i") val coverId: Int? = null,
    @SerialName("edition_count") val editionCount: Int = 0,
)

@Serializable
internal data class Reference(
    val key: String,
)

@Serializable
internal data class Edition(
    val works: List<Reference> = emptyList(),
    val covers: List<Int?> = emptyList(),
    val languages: List<Reference> = emptyList(),
    @SerialName("publish_date") val publishDate: String? = null,
) {
    /** From a key like `/languages/eng`. */
    fun findLanguage(): String? = languages.singleOrNull()?.key?.substringAfterLast('/')
}

@Serializable
internal data class EditionsAnswer(
    val entries: List<Edition> = emptyList(),
)

/** Works and authors that were merged with others only have the [location] of the other one. */
@Serializable
internal data class Work(
    val location: String? = null,
    val description: JsonElement? = null,
    val subjects: List<String> = emptyList(),
    val covers: List<Int?> = emptyList(),
    val authors: List<WorkAuthor> = emptyList(),
    @SerialName("first_publish_date") val firstPublishDate: String? = null,
)

@Serializable
internal data class WorkAuthor(
    val author: Reference? = null,
)

@Serializable
internal data class Author(
    val location: String? = null,
    val name: String = "",
    val bio: JsonElement? = null,
    val photos: List<Int?> = emptyList(),
)

private const val MAX_TEXT_LENGTH = 10_000
private const val MAX_GENRES = 5
private val SOURCE_REFERENCE = Regex("\\(?\\[(?:source|\\d+)]\\s*(?:\\[\\d+]|\\([^)]*\\))?\\)?", RegexOption.IGNORE_CASE)
private val LINK = Regex("\\[([^\\]]+)](?:\\[\\d+]|\\([^)]*\\))")
private val SEPARATOR_LINE = Regex("(?m)^\\s*(?:-{3,}|\\*{3,}|_{3,}|\\[\\d+]:.*)\\s*$")
private val GENRE = Regex("\\p{L}[\\p{L}'&-]*(?: [\\p{L}'&-]+){0,2}")
private const val MAX_GENRE_LENGTH = 30
private val YEAR = Regex("(?<!\\d)(1\\d{3}|20\\d{2})(?!\\d)")

/** Readers also use the subjects for their own lists. */
private val NO_GENRES = setOf(
    "accessible book",
    "general",
    "in library",
    "internet archive wishlist",
    "large type books",
    "open library staff picks",
    "overdrive",
    "popular print disabled books",
    "protected daisy",
    "reading level",
)

/** Texts are either a string or an object. What follows below a line are links to other sites. */
internal fun JsonElement?.toPlainText(): String? {
    val text = (this as? JsonObject)?.get("value") ?: this
    return (text as? JsonPrimitive)
        ?.contentOrNull
        ?.replace("\r\n", "\n")
        ?.split(SEPARATOR_LINE, limit = 2)
        ?.first()
        ?.replace(SOURCE_REFERENCE, "")
        ?.replace(LINK, "$1")
        ?.trim()
        ?.take(MAX_TEXT_LENGTH)
        ?.ifEmpty { null }
}

internal fun List<String>.toGenres(): List<String> =
    map(String::trim)
        .filter { it.length <= MAX_GENRE_LENGTH && GENRE.matches(it) && it.lowercase() !in NO_GENRES }
        .map { it.replaceFirstChar(Char::uppercase) }
        .distinctBy(String::lowercase)
        .take(MAX_GENRES)

/** From dates like `August 1965` and `1965-08-01`. */
internal fun String.findYear(): Int? = YEAR.find(this)?.value?.toInt()

/** Missing pictures are -1. */
internal fun List<Int?>.firstPicture(): Int? = firstOrNull { it != null && it > 0 }
