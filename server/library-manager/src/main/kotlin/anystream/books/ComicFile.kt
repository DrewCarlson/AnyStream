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
package anystream.books

import anystream.models.api.BookFormat

private val PAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
private val DIGITS = Regex("\\d+")

/** The pages of a comic in their order. Only the names count here, other files are found when they are read. */
internal fun BookArchive.pages(): List<String> =
    names
        .filter { name ->
            name.substringAfterLast('.', "").lowercase() in PAGE_EXTENSIONS &&
                name.split('/').none { it.startsWith('.') || it == "__MACOSX" }
        }.sortedWith(compareBy({ sortNumbers(it) }, { it }))

/** Page 10 comes after page 9. */
private fun sortNumbers(name: String): String = name.lowercase().replace(DIGITS) { it.value.trimStart('0').padStart(20, '0') }

/** What `ComicInfo.xml` says, null when there is none. */
internal fun BookArchive.readComicInfo(): BookTags? {
    val file = names.find { it.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true) } ?: return null
    val info = read(file, MAX_METADATA_BYTES)?.let(::readXml)?.takeIf { it.name == "ComicInfo" } ?: return null

    fun value(name: String) = info.child(name)?.text
    return BookTags(
        title = value("Title"),
        author = (value("Writer") ?: value("Penciller"))?.splitNames()?.joinToString(", "),
        series = value("Series"),
        number = (value("Number") ?: value("Volume"))?.let(::normalizeNumber),
        year = value("Year")?.toIntOrNull()?.takeIf { it in YEARS },
        genres = value("Genre")?.splitNames().orEmpty(),
        description = value("Summary"),
        isRightToLeft = value("Manga") == "YesAndRightToLeft",
    )
}

private fun String.splitNames(): List<String> = split(',', ';').map(String::trim).filter(String::isNotEmpty).distinct()

internal const val MAX_METADATA_BYTES = 8 * 1024 * 1024

/** Files also say 0, -1 or 0101 for none. */
internal val YEARS = 1000..9999

/** What files say, with the gaps filled by their [names]. */
internal fun BookTags.complete(names: BookTags): BookTags {
    // The number of another series would be wrong.
    val hasSeries = series != null
    return copy(
        title = title ?: names.title,
        author = author ?: names.author,
        series = series ?: names.series,
        number = number ?: names.number.takeIf { !hasSeries || names.series?.let(::normalizeName) == series?.let(::normalizeName) },
        year = year ?: names.year,
    )
}

/** Issues without a title of their own are called like their series. */
internal fun BookTags.titleOf(format: BookFormat): String? =
    if (format == BookFormat.COMIC && title == null && series != null) {
        if (number == null) series else "$series #$number"
    } else {
        title
    }
