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
package anystream.audiobook

import anystream.books.parseIsbn
import anystream.db.AudiobookMark
import anystream.db.AudiobookTags
import anystream.db.normalizeName
import anystream.models.normalizeLanguage
import anystream.music.createTags
import anystream.music.splitYear
import kotlin.time.Duration

/** The names that only files of audiobooks have. */
internal val BOOK_TAG_NAMES = listOf(
    "narrator",
    "narratedby",
    "composer",
    "series",
    "mvnm",
    "movementname",
    "series-part",
    "series_part",
    "seriespart",
    "mvin",
    "movement",
    "grouping",
    "isbn",
    "publisher",
    "language",
)

internal val DESCRIPTION_TAG_NAMES = listOf("description", "synopsis", "comment")

/** One file is usually a whole book, others are its chapters. */
private val WHOLE_BOOK_EXTENSIONS = setOf("m4b")

private const val PART = "(?:cd|dis[ck]|part|pt|teil)[ ._-]*(\\d{1,3})(?:\\s*(?:of|von|/)\\s*\\d{1,3})?"
private const val SEPARATOR = " - "
private val PART_FOLDER = Regex("$PART(?:\\D.*)?", RegexOption.IGNORE_CASE)
private val PART_AT_END = Regex("[\\s,:_-]*(?:[(\\[]|\\b)(?:$PART|\\d{1,3}\\s*(?:of|von)\\s*\\d{1,3})[)\\]]?$", RegexOption.IGNORE_CASE)
private val DISC_AT_END =
    Regex("[\\s,:_-]*(?:[(\\[]|\\b)(?:cd|dis[ck])[ ._-]*\\d{1,3}(?:\\s*(?:of|von|/)\\s*\\d{1,3})?[)\\]]?$", RegexOption.IGNORE_CASE)
private val EDITION = Regex("\\s*[(\\[](?:un|unge|ge)?(?:abridged|kürzt[^)\\]]*|audiobook|hörbuch)[)\\]]", RegexOption.IGNORE_CASE)
private val NARRATOR = Regex("\\{([^}]+)}")
private val BRACKETS = Regex("\\s*(?:\\[[^]]*]|\\{[^}]*})\\s*")
private val CHAPTER_NUMBER = Regex("^\\d{1,4}(?:\\s*[-_.)]\\s*|\\s+)(?=.*\\D)")
private const val SERIES_WORD = "(?:book|vol(?:ume|\\.)?|band|buch|teil|#)"
private val SERIES_AT_START = Regex("(?:$SERIES_WORD\\s*)?(\\d{1,3}(?:\\.\\d{1,2})?)(?:\\s*[-_:]\\s*|\\.\\s+)(.+)", RegexOption.IGNORE_CASE)
private val SERIES_WITH_PART = Regex("(.+?)[\\s,:-]*(?:\\b|(?=#))$SERIES_WORD\\s*(\\d{1,3}(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
private val NO_WORD = Regex("[^\\p{L}\\p{N}]+")
private val NAME_SEPARATORS = Regex("\\s*[;/&]\\s*")

/** What the names of the folders and the file tell, all of it can be missing. */
internal data class BookNames(
    val title: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val series: String? = null,
    val seriesPart: String? = null,
    val year: Int? = null,
    val chapter: String? = null,
)

/** Whether files with this [extension] are usually a whole book. */
internal fun isWholeBook(extension: String): Boolean = extension.lowercase() in WHOLE_BOOK_EXTENSIONS

/** Whether a folder only separates the files of the book in the folder above, like `CD 1`. */
internal fun isPartFolder(folder: String): Boolean = PART_FOLDER.matches(folder.trim())

/** Authors like `Terry Pratchett & Neil Gaiman`, but not the comma in `Pratchett, Terry`. */
internal fun splitNames(names: String): List<String> =
    names
        .split(NAME_SEPARATORS)
        .flatMap { part -> part.split(", ").takeIf { list -> list.all { ' ' in it.trim() } } ?: listOf(part) }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinctBy(::normalizeName)

/**
 * What is known without tags.
 *
 * @param folders below the root of the library, like `Author/Title` or `Author/Series/2 - Title (1999) {Narrator}/CD 1`.
 */
internal fun parseBookNames(
    folders: List<String>,
    fileName: String,
    isWholeBook: Boolean,
): BookNames {
    val bookFolders = folders.dropLastWhile(::isPartFolder)
    val ownName = fileName
        .replace('_', ' ')
        .replace(PART_AT_END, "")
        .trim()
        .ifEmpty { fileName }
    val folder = bookFolders.lastOrNull()
    // Several books can be next to each other in the folder of their author or series.
    val isOwnBook = folder == null || (isWholeBook && !isSameBook(folder, ownName, isTop = bookFolders.size == 1))
    val names = if (isOwnBook) bookFolders + ownName else bookFolders
    val series = names.dropLast(1).lastOrNull().takeIf { names.size > 2 }
    val author = when (names.size) {
        1 -> null
        2 -> names.first()
        else -> names[names.size - 3]
    }
    val name = names.last()
    val plain = name
        .replace(EDITION, "")
        .replace(BRACKETS, " ")
        .trim()
        .ifEmpty { name }
    val (withoutYear, year) = splitYear(plain)
    val withoutAuthor = when {
        author != null -> withoutYear.removePrefix("$author$SEPARATOR")
        SEPARATOR in withoutYear && !SERIES_AT_START.matches(withoutYear) -> withoutYear.substringAfter(SEPARATOR)
        else -> withoutYear
    }
    val numbered = SERIES_AT_START.matchEntire(withoutAuthor).takeIf { series != null }
    val (title, otherYear) = splitYear(numbered?.groupValues?.get(2) ?: withoutAuthor)
    return BookNames(
        title = title.trim(),
        authors = (author ?: withoutYear.takeIf { it != withoutAuthor }?.substringBefore(SEPARATOR))?.let(::splitNames).orEmpty(),
        narrators = NARRATOR
            .find(name)
            ?.groupValues
            ?.get(1)
            ?.let(::splitNames)
            .orEmpty(),
        series = series?.trim(),
        seriesPart = numbered?.groupValues?.get(1)?.withoutZeros(),
        year = year ?: otherYear,
        chapter = if (isOwnBook) null else ownName.replace(CHAPTER_NUMBER, "").trim().ifEmpty { null },
    )
}

private fun isSameBook(
    folder: String,
    fileName: String,
    isTop: Boolean,
): Boolean {
    // Like `Author/Author - Title.m4b`.
    if (isTop && fileName.startsWith("$folder$SEPARATOR", ignoreCase = true)) return false
    val folderWords = wordsOf(folder)
    val fileWords = wordsOf(fileName)
    return fileWords in folderWords || folderWords in fileWords
}

/** With a space around each word, so that no part of a word is found. */
private fun wordsOf(name: String): String {
    val title = splitYear(name.replace(EDITION, "").replace(BRACKETS, " ").trim()).first
    return " ${normalizeName(title).replace(NO_WORD, " ").trim()} "
}

private fun String.withoutZeros(): String = trimStart('0').let { if (it.isEmpty() || it.startsWith('.')) "0$it" else it }

/**
 * Fill the gaps of [tags] with what the [names] tell.
 *
 * @param tags by their names in lower case.
 */
internal fun completeBook(
    tags: Map<String, String>,
    names: BookNames,
    isWholeBook: Boolean,
    duration: Duration = Duration.ZERO,
    chapters: List<AudiobookMark> = emptyList(),
    hasPicture: Boolean = false,
): AudiobookTags {
    val read = createTags(tags)
    val authors = (read.albumArtist ?: read.artist)?.let(::splitNames).orEmpty().ifEmpty { names.authors }
    val narrators = (tags["narrator"] ?: tags["narratedby"])?.let(::splitNames)
        // Many programs store them as the composer, and others the author as well.
        ?: tags["composer"]?.let(::splitNames).orEmpty().filter { name -> authors.none { normalizeName(it) == normalizeName(name) } }
    val seriesTag = listOf("series", "mvnm", "movementname").firstNotNullOfOrNull(tags::get)
    val withPart = (seriesTag ?: tags["grouping"])?.let(SERIES_WITH_PART::matchEntire)
    // The folder is the one of the author when there are others above it.
    val folderSeries = names.series.takeIf { name -> name != null && authors.none { normalizeName(it) == normalizeName(name) } }
    val part = listOf("series-part", "series_part", "seriespart", "mvin", "movement").firstNotNullOfOrNull(tags::get)
    val title = (read.album ?: read.title.takeIf { isWholeBook })
        ?.let {
            it
                .replace(EDITION, "")
                .replace(DISC_AT_END, "")
                .trim()
                .ifEmpty { it }
        }
    return AudiobookTags(
        title = title ?: names.title.orEmpty(),
        authors = authors,
        narrators = narrators.ifEmpty { names.narrators },
        series = withPart?.groupValues?.get(1) ?: seriesTag ?: folderSeries,
        seriesPart = part?.substringBefore('/')?.trim()?.withoutZeros()
            ?: withPart?.groupValues?.get(2)?.withoutZeros()
            ?: names.seriesPart.takeIf { folderSeries != null },
        year = read.year ?: names.year,
        description = DESCRIPTION_TAG_NAMES.firstNotNullOfOrNull(tags::get),
        genres = read.genres.filterNot { it.startsWith("audiobook", ignoreCase = true) || it.equals("hörbuch", ignoreCase = true) },
        chapter = read.title.takeUnless { isWholeBook } ?: names.chapter,
        disc = read.disc,
        number = read.number,
        duration = duration,
        chapters = chapters,
        hasPicture = hasPicture,
        isbn = tags["isbn"]?.let(::parseIsbn),
        publisher = tags["publisher"],
        language = tags["language"]?.let(::normalizeLanguage),
    )
}
