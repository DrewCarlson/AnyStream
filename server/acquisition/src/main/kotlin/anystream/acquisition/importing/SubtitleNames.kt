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
package anystream.acquisition.importing

import anystream.models.languageTag
import anystream.models.normalizeLanguage

private val SEPARATORS = Regex("""[^\p{L}\p{N}-]+""")
private val REGION = Regex("""^[A-Za-z]{2,3}-[A-Za-z]{2}$""")

/** Words that are neither a language nor part of a title, with what the library reads for them. */
private val QUALIFIERS = mapOf(
    "forced" to "forced",
    "foreign" to "forced",
    "sdh" to "sdh",
    "cc" to "sdh",
    "hi" to "sdh",
    "default" to null,
    "full" to null,
)

/** More words are the title of something. */
private const val MAX_WORDS = 3

/** Also of paths with the separators of another system. */
internal val String.fileName: String get() = replace('\\', '/').substringAfterLast('/')
internal val String.fileStem: String get() = fileName.substringBeforeLast('.')
internal val String.fileExtension: String get() = fileName.substringAfterLast('.', "").lowercase()

/**
 * What stands behind the name of the video in the library, like `.en.forced` or `.pt-BR`. Empty when the name says no language.
 *
 * @param subtitle like `Title.eng.srt` or `Subs/Title/2_English.srt`.
 */
internal fun findSubtitleSuffix(
    subtitle: String,
    video: String,
): String {
    val name = subtitle.fileStem
    val isNamedLikeVideo = name.startsWith(video.fileStem, ignoreCase = true)
    val words = name
        .let { if (isNamedLikeVideo) it.drop(video.fileStem.length) else it }
        .split(SEPARATORS)
        .map { it.trim('-') }
        .filter { it.isNotEmpty() && !it.all(Char::isDigit) }
    if (!isNamedLikeVideo && words.size > MAX_WORDS) return findLastWords(words.takeLast(2))
    return findLastWords(words)
}

/** For another one in the same language, like `.en-2.forced`. The library still finds the language in it. */
internal fun numberSubtitleSuffix(
    suffix: String,
    number: Int,
): String {
    if (suffix.isEmpty()) return ".$number"
    val language = suffix.drop(1).substringBefore('.')
    return ".$language-$number" + suffix.drop(language.length + 1)
}

private fun findLastWords(words: List<String>): String {
    var qualifier: String? = null
    var isHindi = false
    for ((index, word) in words.withIndex().reversed()) {
        val key = word.lowercase()
        if (key in QUALIFIERS) {
            if (qualifier != "forced") qualifier = QUALIFIERS[key] ?: qualifier
            isHindi = key == "hi"
            continue
        }
        val tag = findTag(word) ?: continue
        // Some names have it before the language.
        if (qualifier == null && index > 0) qualifier = words[index - 1].lowercase().takeIf { it != "hi" }?.let(QUALIFIERS::get)
        return listOfNotNull(tag, qualifier).joinToString("") { ".$it" }
    }
    // The code of Hindi also stands for subtitles for people who can't hear the sound.
    return if (isHindi) ".hi" else ""
}

private fun findTag(word: String): String? {
    if (REGION.matches(word)) {
        val language = languageTag(normalizeLanguage(word.substringBefore('-')) ?: return null) ?: return null
        return language + "-" + word.substringAfter('-').uppercase()
    }
    return normalizeLanguage(word)?.let(::languageTag)
}
