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
package anystream.components.media

import anystream.models.CreditJob
import anystream.models.CrewCredit
import anystream.models.MediaExtras
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Person
import anystream.models.Rating
import anystream.models.TagId
import anystream.models.api.MovieResponse
import anystream.models.api.PersonResponse
import anystream.presentation.media.PlayModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class MediaDetailsTest {
    private val movie = Movie(
        id = MetadataId("movie"),
        title = "Movie",
        overview = "",
        tmdbId = 5,
        imdbId = "tt1",
        runtime = 61.minutes,
        // Stays in its year in every time zone.
        releaseDate = Instant.parse("2020-01-01T00:00:00Z"),
        createdAt = Instant.fromEpochSeconds(0),
        tmdbRating = 78,
        contentRating = null,
    )
    private val person = Person(TagId("person"), "Person", tmdbId = null)

    @Test
    fun showsRatingsLikeTheirSites() {
        val ratings = listOf(
            Rating("imdb", 8.0),
            Rating("rottentomatoes", 94.0),
            Rating("metacritic", 74.0),
            Rating("letterboxd", 3.8),
            Rating("tmdb", 0.0),
        )
        val details = MediaDetails(MovieResponse(movie, extras = MediaExtras(ratings = ratings)))
        assertEquals(
            listOf("IMDb 8.0", "Rotten Tomatoes 94%", "Metacritic 74", "Letterboxd 3.8"),
            details.ratings.map { "${it.sourceName} ${it.text()}" },
        )
        assertEquals("https://www.imdb.com/title/tt1", details.ratingUrl(ratings.first()))
        assertEquals(null, details.ratingUrl(ratings[1]))
    }

    @Test
    fun usesWhatOlderServersSend() {
        val details = MediaDetails(MovieResponse(movie))
        assertEquals(listOf("TMDB 7.8"), details.ratings.map { "${it.sourceName} ${it.text()}" })
        assertEquals(listOf("2020", "1 hr 1 min"), details.facts)
        assertEquals(null, details.originalTitle)
    }

    @Test
    fun hidesAnOriginalTitleThatDoesNotDiffer() {
        fun originalTitle(title: String) = MediaDetails(MovieResponse(movie, extras = MediaExtras(originalTitle = title))).originalTitle
        assertEquals(null, originalTitle("MOVIE"))
        assertEquals("Le Film", originalTitle("Le Film"))
    }

    @Test
    fun listsEveryoneOfTheCrewOnce() {
        val crew = listOf(CreditJob.DIRECTOR, CreditJob.WRITER, CreditJob.WRITER).map { CrewCredit(person, it) }
        assertEquals(mapOf(person to "Director, Writer"), MediaDetails(MovieResponse(movie, crew = crew)).crew)
    }

    @Test
    fun describesAPerson() {
        val response = PersonResponse(
            person = person,
            movies = listOf(movie),
            characters = mapOf(movie.id to listOf("Ava", "")),
            jobs = mapOf(movie.id to listOf(CreditJob.DIRECTOR)),
        )
        assertEquals("Acting, Director · 1 title", response.summary())
        assertEquals("2020 · as Ava · Director", response.part(movie.id, "2020"))
        assertEquals("0 titles", PersonResponse(person).summary())
    }

    @Test
    fun onlyResumesTheFileWithThePosition() {
        val play = PlayModel(MediaLinkId("a"), "Resume", .5f, 30.minutes)
        assertEquals(play, play.forFile(MediaLinkId("a")))
        assertEquals(PlayModel(MediaLinkId("b"), "Play", null, null), play.forFile(MediaLinkId("b")))
    }
}
