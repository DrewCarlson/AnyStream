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

import java.time.LocalDate
import kotlin.time.Duration

/** Finds titles and what is known about them. The server only asks when it finds nothing itself, or when a user searches. */
public interface MetadataProvider {
    /** Of the titles this provider knows. */
    public val kinds: Set<TitleKind> get() = setOf(TitleKind.MOVIE, TitleKind.TV_SHOW)

    /** Titles that fit to the [query], the best ones first. */
    public suspend fun search(query: TitleQuery): List<TitleMatch>

    /**
     * Everything about the title with the [id], null when it doesn't exist. Called again from time to time to refresh
     * it. A title with another id is refused.
     */
    public suspend fun load(
        kind: TitleKind,
        id: String,
    ): Title?

    /** The content of a [Picture], null to let the server load it when the address starts with http:// or https://. */
    public suspend fun loadPicture(address: String): ByteArray? = null
}

public enum class TitleKind { MOVIE, TV_SHOW }

public class TitleQuery(
    public val kind: TitleKind,
    /** From the name of a file or folder, or what a user entered. */
    public val name: String,
) {
    public var year: Int? = null
}

public class TitleMatch(
    /** See [Title.id]. */
    public val id: String,
    public val name: String,
) {
    public var year: Int? = null
    public var overview: String? = null

    /** The web address of a picture, that browsers can load. */
    public var posterUrl: String? = null
}

/** A movie or a show. */
public class Title(
    /**
     * Known to this provider only, and always the same for the same title. At most 200 letters from A to Z, digits,
     * dots and underscores.
     */
    public val id: String,
    public val name: String,
) {
    public var originalName: String? = null

    /** Where lists have the title, like "Matrix, The". Null for the usual place. */
    public var sortName: String? = null
    public var overview: String? = null
    public var year: Int? = null

    /** Of a movie, or of the first episode. */
    public var releaseDate: LocalDate? = null

    /** Like PG-13, together with the [contentRatingCountry]. The age limits of users depend on it. */
    public var contentRating: String? = null

    /** An ISO 3166-1 code with two letters, like US. */
    public var contentRatingCountry: String? = null

    /** Of The Movie Database. Files with an NFO file are also found by it. */
    public var tmdbId: Int? = null
    public var genres: List<String> = emptyList()
    public var people: List<Person> = emptyList()
    public var pictures: List<Picture> = emptyList()
    public var ratings: List<Rating> = emptyList()

    /** The id of a video on YouTube. */
    public var trailerId: String? = null

    /** Movies only. */
    public var tagline: String? = null

    /** Movies only. */
    public var runtime: Duration? = null

    /** Movies only, like tt0133093. */
    public var imdbId: String? = null

    /** Movies only. */
    public var studios: List<String> = emptyList()

    /** Shows only. */
    public var network: String? = null

    /** Shows only, null when it is unknown. */
    public var isEnded: Boolean? = null

    /** Shows only. */
    public var seasons: List<Season> = emptyList()
}

public class Season(
    /** 0 for specials. */
    public val number: Int,
) {
    public var name: String? = null
    public var overview: String? = null
    public var airDate: LocalDate? = null
    public var pictures: List<Picture> = emptyList()
    public var episodes: List<Episode> = emptyList()
}

public class Episode(
    public val number: Int,
    public val name: String,
) {
    public var overview: String? = null
    public var airDate: LocalDate? = null
    public var runtime: Duration? = null
    public var people: List<Person> = emptyList()

    /** The [PictureType.POSTER] of an episode is a scene of it. */
    public var pictures: List<Picture> = emptyList()
}

public class Person(
    public val name: String,
    public val role: PersonRole,
) {
    /** Actors only. */
    public var character: String? = null
    public var tmdbId: Int? = null

    /** A web address. */
    public var pictureUrl: String? = null
}

public enum class PersonRole { ACTOR, DIRECTOR, PRODUCER, WRITER, CREATOR }

public class Picture(
    public val type: PictureType,
    /** A web address, or anything else that [MetadataProvider.loadPicture] understands. */
    public val address: String,
)

public enum class PictureType { POSTER, BACKDROP }

public class Rating(
    /** The name of the site in lower case, like imdb. */
    public val source: String,
    /** From 0 to 10 for imdb, tmdb, tvdb and trakt, and from 0 to 100 for all others. */
    public val value: Double,
) {
    public var votes: Int? = null
}
