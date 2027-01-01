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

import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.client.util.text
import anystream.models.CastCredit
import anystream.models.CreditJob
import anystream.models.CrewCredit
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.Episode
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Person
import anystream.models.ProblemCode
import anystream.models.Rating
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.TagId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.api.EpisodeResponse
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemProblemView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.MovieResponse
import anystream.models.api.PersonResponse
import anystream.models.api.SeasonResponse
import anystream.presentation.media.PersonModel
import anystream.presentation.media.TrackModel
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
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
    fun aSeasonIsCalledByItsNumberAndName() {
        val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
        val season = TvSeason(MetadataId("s17"), "Blood War", "", 17, airDate = null, tmdbId = null)
        val details = MediaDetails(SeasonResponse(show, season))
        assertEquals("Season 17 · Blood War", details.title)
        assertEquals("Show · Season 17 · Blood War", details.toDownloadTitle().name)
    }

    @Test
    fun genresOfSeasonsAndEpisodesLeadToTheLibraryOfTheirShow() {
        val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
        val season = TvSeason(MetadataId("s1"), "", "", 1, airDate = null, tmdbId = null)
        val episode = Episode(MetadataId("e1"), show.id, season.id, "Pilot", 1, "", null, 1, 1, null)
        val library = LibraryId("library")
        listOf(SeasonResponse(show, season, libraryId = library), EpisodeResponse(episode, show, libraryId = library)).forEach {
            val details = MediaDetails(it)
            assertEquals(library, details.genreLibraryId)
            assertEquals(null, details.libraryId)
        }
        assertEquals(library, MediaDetails(MovieResponse(movie, libraryId = library)).genreLibraryId)
    }

    @Test
    fun hidesAnOriginalTitleThatDoesNotDiffer() {
        fun originalTitle(title: String) = MediaDetails(MovieResponse(movie, extras = MediaExtras(originalTitle = title))).originalTitle
        assertEquals(null, originalTitle("MOVIE"))
        assertEquals("Le Film", originalTitle("Le Film"))
    }

    @Test
    fun listsEveryoneOnceWithTheCastFirst() {
        val actor = Person(TagId("actor"), "Actor", tmdbId = null)
        val crew = listOf(CreditJob.DIRECTOR, CreditJob.WRITER, CreditJob.WRITER).map { CrewCredit(person, it) }
        val cast = listOf(CastCredit(actor, "", 0), CastCredit(person, "Ava", 1))
        assertEquals(
            listOf(PersonModel(actor, ""), PersonModel(person, "Ava, Director, Writer")),
            MediaDetails(MovieResponse(movie, cast = cast, crew = crew)).people,
        )
    }

    @Test
    fun everyVoiceOfACharacterHasACard() {
        val voices = listOf("Haru Sano" to "ja", "Dana Wells" to "en").map { (name, language) ->
            CastCredit(Person(TagId(name.substringBefore(' ')), name, tmdbId = null), "Aki Morita", 0, language, listOf("1"))
        }
        val root = document.createElement("div")
        val details = MediaDetails(MovieResponse(movie, cast = voices + CastCredit(person, "Ren", 1)))
        val composition = renderComposable(root) { FakeApp(FakeServer().client, FakeRouter()) { MediaPeople(details) } }
        assertEquals(
            listOf<String?>("Haru Sano (JP)", "Dana Wells (EN)", "Person"),
            root.all(".as-media-person-name").map { it.textContent },
        )
        assertEquals(listOf<String?>("Aki Morita", "Aki Morita", "Ren"), root.all(".as-media-person-part").map { it.textContent })
        assertEquals(
            listOf(
                "/person/Haru" to "Haru Sano, Japanese, Aki Morita",
                "/person/Dana" to "Dana Wells, English, Aki Morita",
                "/person/person" to null,
            ),
            root.all("a.as-media-person").map { it.getAttribute("href") to it.getAttribute("aria-label") },
        )
        // Only the last one is about somebody else.
        assertEquals(1, root.all(".as-media-person-group").size)
        composition.dispose()
    }

    @Test
    fun theSourceOfVoiceActorsHasALink() {
        fun findLinks(language: String?): List<Pair<String?, String?>> {
            val root = document.createElement("div")
            val details = MediaDetails(MovieResponse(movie, cast = listOf(CastCredit(person, "Aki", 0, language))))
            val composition = renderComposable(root) { MediaDetailsSection(details, response = null, canManage = false) }
            return root.all(".as-media-facts a").map { it.textContent to it.getAttribute("href") }.also { composition.dispose() }
        }
        assertEquals(listOf<Pair<String?, String?>>("Voice actors from AniList" to "https://anilist.co"), findLinks("ja"))
        assertEquals(emptyList(), findLinks(language = null))
    }

    @Test
    fun onlyTheFirstOfManyTracksAreShown() =
        runTest {
            val root = document.createElement("div")
            val tracks = List(9) { TrackModel("English", "Commentary $it") }
            val composition = renderComposable(root) { MediaTracks("Audio", tracks) }

            fun rows() = root.querySelectorAll("li").length

            fun press() = root.querySelector("button").unsafeCast<HTMLButtonElement>().click()
            assertEquals("English Commentary 0", root.querySelector("li")?.textContent)
            assertEquals(4, rows())
            assertEquals("Show all 9", root.querySelector("button")?.textContent)
            press()
            waitUntil { rows() == 9 }
            press()
            waitUntil { rows() == 4 }
            composition.dispose()
        }

    @Test
    fun theNextEpisodeIsNeverHidden() {
        assertEquals(0, shownEpisodes(total = 0, upNextIndex = -1))
        assertEquals(13, shownEpisodes(total = 13, upNextIndex = -1))
        assertEquals(10, shownEpisodes(total = 14, upNextIndex = 2))
        assertEquals(18, shownEpisodes(total = 24, upNextIndex = 15))
        assertEquals(24, shownEpisodes(total = 24, upNextIndex = 20))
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
    fun whatKeepsAFileFromBeingPlayedIsShownFirst() =
        runTest {
            val epoch = Instant.fromEpochSeconds(0)
            val codes = mapOf(
                "a" to listOf(ProblemCode.UNCERTAIN_MATCH, ProblemCode.PROBE_FAILED),
                "b" to listOf(ProblemCode.UNCERTAIN_MATCH),
            )
            val server = FakeServer()
            val links = codes.map { (id, found) ->
                val linkId = MediaLinkId(id)
                val problems = found.mapIndexed { index, code ->
                    ItemProblemView(index.toLong(), linkId, Stage.ANALYZE, "", code, null, null, 1, 1, RunCause.USER, null)
                }
                val summary = ItemSummaryView(
                    mediaLinkId = linkId,
                    libraryId = null,
                    libraryName = null,
                    filePath = "/movies/$id.mkv",
                    lifecycleState = LifecycleState.SCANNED,
                    lifecycleUpdatedAt = 1,
                    metadataId = movie.id,
                    metadataTitle = movie.title,
                    verbState = ItemVerbState.BROKEN,
                    problems = problems,
                )
                server.bodies["/api/activity/items/$id"] = json.encodeToString(ItemDetailView(summary))
                MediaLink(
                    id = linkId,
                    metadataId = movie.id,
                    directoryId = DirectoryId("movies"),
                    filePath = "/movies/$id.mkv",
                    descriptor = Descriptor.VIDEO,
                    mediaKind = MediaKind.MOVIE,
                    type = MediaLinkType.LOCAL,
                    createdAt = epoch,
                    updatedAt = epoch,
                )
            }
            val response = MovieResponse(movie, mediaLinks = links)
            val root = document.createElement("div")
            val composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { MediaDetailsSection(MediaDetails(response), response, canManage = true) }
            }
            waitUntil { root.all(".as-folder-status-problem").size == 2 }
            assertEquals(
                listOf<Pair<String?, Boolean>>(
                    ProblemCode.PROBE_FAILED.text().title to true,
                    ProblemCode.UNCERTAIN_MATCH.text().title to false,
                ),
                root.all(".as-folder-status-problem").map { it.textContent to it.classList.contains("blocking") },
            )
            composition.dispose()
        }
}
