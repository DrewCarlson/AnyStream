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
package anystream.plugin.api

/** Finds subtitles for videos. */
public interface SubtitleProvider {
    /**
     * Subtitles that fit to the [query], the best ones first.
     *
     * @throws UserMessageException to tell users why it isn't possible.
     */
    public suspend fun search(query: SubtitleQuery): List<SubtitleMatch>

    /**
     * The content of the file with the [SubtitleMatch.id] in the SubRip format (.srt).
     *
     * @throws UserMessageException to tell users why it isn't possible.
     */
    public suspend fun download(id: String): ByteArray
}

public class SubtitleQuery(
    /** An ISO 639-2/T code with three letters, like eng or deu. */
    public val language: String,
    /** Of the video, without its folder. */
    public val fileName: String,
    /** Of the movie or the show. */
    public val name: String,
) {
    public var year: Int? = null

    /** The hash of OpenSubtitles, null when the file can't be read. */
    public var hash: String? = null

    /** Of the movie or the show, like the [tmdbId]. */
    public var imdbId: String? = null
    public var tmdbId: Int? = null

    /** Null for movies. */
    public var season: Int? = null

    /** Null for movies. */
    public var episode: Int? = null
}

public class SubtitleMatch(
    /** Known to this provider only. */
    public val id: String,
) {
    /** The version of the video that it was made for, often the name of a file. */
    public var release: String? = null

    /** Made for exactly the same file, so its timing is right. */
    public var isExactMatch: Boolean = false

    /** Only translates parts in foreign languages. */
    public var isForced: Boolean = false
    public var isHearingImpaired: Boolean = false

    /** The server never chooses those itself. */
    public var isMachineTranslated: Boolean = false
    public var downloads: Int = 0
}
