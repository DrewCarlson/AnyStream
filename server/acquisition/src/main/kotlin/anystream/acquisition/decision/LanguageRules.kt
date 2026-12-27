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
package anystream.acquisition.decision

import anystream.acquisition.release.ReleaseLanguages

private const val ENGLISH = "eng"

/**
 * Whether it has the [wanted] language as far as its name tells. A name that says nothing stands for the original language, like
 * one that says so. The tracks of the finished file decide in the end.
 */
fun ReleaseLanguages.has(
    wanted: AudioLanguage,
    originalLanguage: String?,
    /** What a release has that only says that there are several, set for each provider. */
    multiLanguages: Set<String>,
): Boolean {
    if (wanted == AudioLanguage.Any) return true
    val code = wanted.toCode(originalLanguage)
    val isOriginal = wanted == AudioLanguage.Original || code == originalLanguage
    return when {
        code != null && code in audio -> true
        isOriginal && (hasOriginal || hasSeveral || !isStated) -> true
        else -> hasSeveral && code in multiLanguages
    }
}

/**
 * Whether the name itself tells that it has the [wanted] language. Always true for English and when the language isn't known: names
 * of other titles often only leave it out because the sound is English.
 */
fun ReleaseLanguages.states(
    wanted: AudioLanguage,
    originalLanguage: String?,
    multiLanguages: Set<String>,
): Boolean {
    val code = wanted.toCode(originalLanguage)
    if (code == null || code == ENGLISH) return true
    return code in audio || (hasOriginal && code == originalLanguage) || (hasSeveral && code in multiLanguages)
}

/** Null when every language is fine, or when it isn't known. */
private fun AudioLanguage.toCode(originalLanguage: String?): String? =
    when (this) {
        AudioLanguage.Any -> null
        AudioLanguage.Original -> originalLanguage
        is AudioLanguage.Chosen -> code
    }
