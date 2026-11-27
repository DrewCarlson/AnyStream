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
package anystream.data

import anystream.models.BonusFile
import anystream.models.ExtraType
import anystream.models.MediaLink
import anystream.models.filename
import kotlin.time.Duration

private val EXTRA_SUFFIX = Regex(
    """(?:[-._](trailer|sample)|-(featurette|behindthescenes|deleted|interview|scene|short|other)) ?(\d{0,2})$""",
    RegexOption.IGNORE_CASE,
)
private val EXTRA_NAME = Regex("""()(trailer|sample) ?(\d{0,2})$""", RegexOption.IGNORE_CASE)
private val SUFFIX_TYPES = mapOf(
    "trailer" to ExtraType.TRAILER,
    "sample" to ExtraType.SAMPLE,
    "featurette" to ExtraType.FEATURETTE,
    "behindthescenes" to ExtraType.BEHIND_THE_SCENES,
    "deleted" to ExtraType.DELETED_SCENE,
    "interview" to ExtraType.INTERVIEW,
    "scene" to ExtraType.SCENE,
    "short" to ExtraType.SHORT,
    "other" to ExtraType.OTHER,
)

/**
 * The end of names like "Dune (2021)-trailer".
 *
 * @property name what comes before, empty for names like "trailer".
 */
class ExtraSuffix(
    val name: String,
    val type: ExtraType,
    val number: String,
)

/** @param fileName without its extension. */
fun parseExtraSuffix(fileName: String): ExtraSuffix? {
    val match = EXTRA_SUFFIX.find(fileName)?.takeIf { it.range.first > 0 } ?: EXTRA_NAME.matchEntire(fileName) ?: return null
    val (word, otherWord, number) = match.destructured
    return ExtraSuffix(fileName.take(match.range.first), SUFFIX_TYPES.getValue(word.ifEmpty { otherWord }.lowercase()), number)
}

/** @param parentTitle of the movie or show, which isn't repeated. */
internal fun MediaLink.toBonusFile(
    parentTitle: String,
    runtime: Duration?,
): BonusFile {
    val type = ExtraType.entries.firstOrNull { it.name == extraType }
    val fileName = filename.substringBeforeLast('.')
    val suffix = parseExtraSuffix(fileName)
    val name = (suffix?.name ?: fileName).run { if (' ' in this) this else replace('.', ' ').replace('_', ' ') }.trim()
    val ownName = if (isNamedLike(name, parentTitle)) name.substringAfter(" - ", missingDelimiterValue = "") else name
    val title = ownName.ifEmpty { listOf((type ?: ExtraType.OTHER).label, suffix?.number.orEmpty()).joinToString(" ").trim() }
    return BonusFile(id, title, type, runtime)
}

private val SEPARATORS = Regex("""[^\p{L}\p{N}]+""")

/** Whether [name] is the [title] alone or with a year, unlike "Alien Evolution" for "Alien". */
private fun isNamedLike(
    name: String,
    title: String,
): Boolean {
    val words = name
        .substringBefore(" - ")
        .lowercase()
        .split(SEPARATORS)
        .filter(String::isNotEmpty)
    val titleWords = title.lowercase().split(SEPARATORS).filter(String::isNotEmpty)
    val next = words.getOrNull(titleWords.size)
    return words.take(titleWords.size) == titleWords && (next == null || (next.length == 4 && next.all(Char::isDigit)))
}
