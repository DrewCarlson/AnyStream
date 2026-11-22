/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.media.file

import kotlinx.datetime.LocalDate

sealed class ParsedFileNameResult {
    sealed class Tv {
        data class ShowFolder(
            val name: String,
            val year: Int?,
        ) : ParsedFileNameResult()

        data class SeasonFolder(
            val seasonNumber: Int,
        ) : ParsedFileNameResult()

        /**
         * Has an [episodeNumber] in its season, an [airDate], or an [absoluteNumber] that may count all episodes.
         *
         * @property seasonNumber The one of the folder for an [absoluteNumber], if that has one.
         * @property lastEpisodeNumber For files with several episodes, counted like the first one.
         */
        data class EpisodeFile(
            val seasonNumber: Int? = null,
            val episodeNumber: Int? = null,
            val lastEpisodeNumber: Int? = null,
            val absoluteNumber: Int? = null,
            val airDate: LocalDate? = null,
        ) : ParsedFileNameResult()
    }

    data class MovieFile(
        val name: String,
        val year: Int?,
    ) : ParsedFileNameResult()

    object Unknown : ParsedFileNameResult()
}
