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

enum class LanguageMatch {
    /** The name says that it has the wanted language. */
    STATED,

    /** The name says nothing, so it's most likely the original language. */
    ASSUMED,

    /** Has another language, or not surely the wanted one. */
    OTHER,
}

/** Compares with the [wanted] language. The tracks of the finished file decide in the end. */
fun ReleaseLanguages.match(
    wanted: AudioLanguage,
    originalLanguage: String?,
    /** What a release has that only says that there are several, set for each provider. */
    multiLanguages: Set<String>,
): LanguageMatch {
    val code = when (wanted) {
        AudioLanguage.Any -> return LanguageMatch.STATED
        AudioLanguage.Original -> originalLanguage
        is AudioLanguage.Chosen -> wanted.code
    }
    val isOriginal = wanted == AudioLanguage.Original || code == originalLanguage
    return when {
        code != null && code in audio -> LanguageMatch.STATED
        hasOriginal && isOriginal -> LanguageMatch.STATED
        hasSeveral && (isOriginal || code in multiLanguages) -> LanguageMatch.STATED
        !isStated && isOriginal -> LanguageMatch.ASSUMED
        else -> LanguageMatch.OTHER
    }
}
