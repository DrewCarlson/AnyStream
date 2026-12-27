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
package anystream.acquisition.files

/** What a pattern is for, which decides about its tokens and what it must have. */
enum class FileNameKind { MOVIE_FOLDER, MOVIE_FILE, SHOW_FOLDER, SEASON_FOLDER, EPISODE_FILE, DAILY_EPISODE_FILE, ANIME_EPISODE_FILE }

/** Names files and folders by a [text] like `{Movie Title} ({Release Year}) {Quality Full}`. */
interface FileNamePattern {
    val text: String
    val kind: FileNameKind

    /**
     * The name without an extension. Slashes in the pattern separate folders, those in the [values] are replaced like
     * everything else that isn't allowed in names.
     */
    fun format(
        values: FileNameValues,
        options: FileNameOptions = FileNameOptions(),
    ): String
}

/** Reads what users enter. */
interface FileNamePatternParser {
    fun parse(
        text: String,
        kind: FileNameKind,
    ): FileNamePatternResult
}

sealed interface FileNamePatternResult {
    data class Valid(
        val pattern: FileNamePattern,
    ) : FileNamePatternResult

    data class Invalid(
        val problems: List<FileNamePatternProblem>,
    ) : FileNamePatternResult
}

data class FileNamePatternProblem(
    val kind: Kind,
    /** The token or text that it's about. */
    val text: String? = null,
    /** Where that starts in the pattern. */
    val position: Int? = null,
) {
    enum class Kind {
        EMPTY,
        UNKNOWN_TOKEN,

        /** Known, but not for this kind of name. */
        TOKEN_NOT_ALLOWED,
        UNCLOSED_BRACE,
        CHARACTER_NOT_ALLOWED,

        /** Neither has a title with a year, nor the original name. */
        MISSING_TITLE_OR_YEAR,

        /** Has no episode, date or absolute number. */
        MISSING_EPISODE,

        /** The folder of a season without its number. */
        MISSING_SEASON,
    }
}
