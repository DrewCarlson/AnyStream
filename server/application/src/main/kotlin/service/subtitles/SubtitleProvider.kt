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
package anystream.service.subtitles

import anystream.models.api.OnlineSubtitle

/** Finds subtitles in the internet. */
interface SubtitleProvider {
    /** Stored with every subtitle, so it must not change. */
    val id: String

    /** What an administrator has to do before this can be used, null when nothing is missing. */
    suspend fun findProblem(): String?

    /**
     * What fits to the [query], the best one first.
     *
     * @throws SubtitleProviderException with a text for users.
     */
    suspend fun search(query: SubtitleQuery): List<OnlineSubtitle>

    /**
     * The content of a file in the SubRip format.
     *
     * @throws SubtitleProviderException with a text for users.
     */
    suspend fun download(fileId: String): ByteArray
}

data class SubtitleQuery(
    /** An ISO 639-2/T code. */
    val language: String,
    val fileName: String,
    val title: String,
    val year: Int? = null,
    /** See [findMovieHash], null when the file can't be read. */
    val hash: String? = null,
    /** Of the movie or show. */
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    /** Null for movies. */
    val season: Int? = null,
    val episode: Int? = null,
)

/** @param isLimit there is no use in trying anything else for now. */
class SubtitleProviderException(
    override val message: String,
    val isLimit: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)
