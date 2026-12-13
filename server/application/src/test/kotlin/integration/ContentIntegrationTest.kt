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
package anystream.integration

import anystream.models.MediaKind
import anystream.models.api.HomeResponse
import anystream.models.api.MovieResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.TvShowsResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode

private val FULL_LAYOUT =
    """
    /media
    ├── [Movies]/Memento (2000)/Memento (2000).mkv
    └── [TV]/The Pitt (2025)/Season 1
        ├── The Pitt - S01E01 - Pilot.mkv
        └── The Pitt - S01E02 - Episode 2.mkv
    """.trimIndent()

class ContentIntegrationTest :
    FunSpec(
        {

            test("GET /api/media/{id} returns the imported movie") {
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    val movieLib = waitForLibrary(MediaKind.MOVIE, session)

                    val moviesResponse = client.get("/api/library/${movieLib.id.value}") {
                        withSession(session)
                    }
                    moviesResponse.status shouldBe HttpStatusCode.OK
                    val movies = moviesResponse.body<MoviesResponse>().movies
                    movies.size shouldBeGreaterThan 0

                    val movie = movies.first { it.title == "Memento" }
                    val detailResponse = client.get("/api/media/${movie.id.value}") {
                        withSession(session)
                    }
                    detailResponse.status shouldBe HttpStatusCode.OK
                    val detail = detailResponse.body<MovieResponse>()
                    detail.movie.title shouldBe "Memento"
                    detail.movie.tmdbId shouldNotBe null

                    val withExtras = awaitValue("Memento extras") {
                        client
                            .get("/api/media/${movie.id.value}") { withSession(session) }
                            .body<MovieResponse>()
                            .takeIf { it.extras.ratings.isNotEmpty() }
                    }
                    withExtras.movie.tagline shouldBe "Some memories are best forgotten."
                    withExtras.extras.trailerId shouldBe "Rq9eM4ZXRgs"
                    withExtras.extras.ratings
                        .single()
                        .value shouldBe 8.2
                    withExtras.genres.map { it.name }.sorted() shouldBe listOf("Mystery", "Thriller")
                }
            }

            test("GET /api/media/{id} returns the imported tv show with seasons") {
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    val tvLib = waitForLibrary(MediaKind.TV, session)

                    val showsResponse = client.get("/api/library/${tvLib.id.value}") {
                        withSession(session)
                    }
                    val shows = showsResponse.body<TvShowsResponse>().tvShows
                    val show = shows.first { it.name == "The Pitt" }

                    val detail = awaitValue("The Pitt seasons") {
                        val response = client.get("/api/media/${show.id.value}") { withSession(session) }
                        response.status shouldBe HttpStatusCode.OK
                        response.body<TvShowResponse>().takeIf { it.seasons.isNotEmpty() }
                    }
                    detail.tvShow.name shouldBe "The Pitt"
                    detail.seasons.size shouldBeGreaterThan 0
                }
            }

            test("GET /api/home returns recently added movies and shows after import") {
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    // ensure both libraries are populated before hitting /home
                    waitForLibrary(MediaKind.MOVIE, session)
                    waitForLibrary(MediaKind.TV, session)

                    val home = awaitValue("recently added movies and shows") {
                        val response = client.get("/api/home") { withSession(session) }
                        response.status shouldBe HttpStatusCode.OK
                        response.body<HomeResponse>().takeIf {
                            it.recentlyAdded.movies.isNotEmpty() && it.recentlyAdded.tvShows.isNotEmpty()
                        }
                    }
                    home.recentlyAdded.movies.keys
                        .map { it.title } shouldContain "Memento"
                    home.recentlyAdded.tvShows.map { it.name } shouldContain "The Pitt"
                }
            }

            test("GET /api/media/{id} requires authentication") {
                integrationTest {
                    client.get("/api/media/anything").status shouldBe HttpStatusCode.Unauthorized
                }
            }

            test("GET /api/media/{remoteId} never adds a title") {
                integrationTest {
                    val session = signupAdmin()
                    client.get("/api/media/wire:movie:77") { withSession(session) }.status shouldBe HttpStatusCode.NotFound
                    db.fetchCount(db.selectFrom("metadata")) shouldBe 0
                }
            }

            test("GET /api/media/{remoteId} accepts uppercase kind segment via case-insensitive RemoteId") {
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    waitForLibrary(MediaKind.MOVIE, session)
                    // Kind segment is case-insensitive on input; the canonical
                    // form is lowercase. Fetching `wire:MOVIE:77` and
                    // `wire:movie:77` must return the same row.
                    val first = client.get("/api/media/wire:MOVIE:77") { withSession(session) }
                    first.status shouldBe HttpStatusCode.OK

                    val second = client.get("/api/media/wire:movie:77") { withSession(session) }
                    second.status shouldBe HttpStatusCode.OK

                    first.body<MovieResponse>().movie.id shouldBe second.body<MovieResponse>().movie.id
                }
            }

            test("media responses expose an opaque public id, never the wire RemoteId") {
                // The front-end uses the metadata id as a route key; we don't
                // want `wire:movie:77` showing up in URLs. Verify the response
                // body's id is the ObjectId-shaped public form.
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    waitForLibrary(MediaKind.MOVIE, session)
                    val response = client.get("/api/media/wire:movie:77") { withSession(session) }
                    response.status shouldBe HttpStatusCode.OK
                    val movie = response.body<MovieResponse>().movie
                    movie.id.value.contains(':') shouldBe false
                    movie.id.value.length shouldBe 24 // ObjectId hex length
                }
            }

            test("public id round-trips: an id returned by the API can be sent back to fetch the same row") {
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    waitForLibrary(MediaKind.MOVIE, session)
                    // First call: look the title up by RemoteId, capture the public id
                    // the API emits.
                    val initial = client
                        .get("/api/media/wire:movie:77") { withSession(session) }
                        .body<MovieResponse>()
                        .movie
                    initial.id.value.contains(':') shouldBe false

                    // Second call: use that public id as the path param.
                    val followup = client.get("/api/media/${initial.id.value}") { withSession(session) }
                    followup.status shouldBe HttpStatusCode.OK
                    val followupMovie = followup.body<MovieResponse>().movie
                    followupMovie.id shouldBe initial.id
                    followupMovie.tmdbId shouldBe 77
                }
            }

            test("MediaLink.metadataId / rootMetadataId in responses are the public form, matching the parent Movie.id") {
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    waitForLibrary(MediaKind.MOVIE, session)
                    val library = listLibraries(session).first { it.mediaKind == MediaKind.MOVIE }

                    // The link's metadata_id is set by IDENTIFY, after the movie row exists.
                    val moviesResponse = awaitValue("Memento's file link") {
                        val r = client.get("/api/library/${library.id.value}?includeLinks=true") { withSession(session) }
                        r.status shouldBe HttpStatusCode.OK
                        r.body<MoviesResponse>().takeIf { it.mediaLinks.isNotEmpty() }
                    }
                    moviesResponse.movies.shouldNotBeEmpty()
                    val movie = moviesResponse.movies.first { it.title == "Memento" }
                    movie.id.value.contains(':') shouldBe false

                    // The link map is keyed by the link's metadataId; that key
                    // and the link's metadataId field should both be the public
                    // form, identical to the parent Movie.id.
                    val link = moviesResponse.mediaLinks[movie.id]
                    link shouldNotBe null
                    link!!.metadataId shouldBe movie.id
                }
            }

            test("Episode.showId / Episode.seasonId in responses are the public form") {
                integrationTest(libraryFileTree = FULL_LAYOUT) {
                    val session = signupAdmin()
                    waitForLibrary(MediaKind.TV, session)

                    val tvLib = listLibraries(session).first { it.mediaKind == MediaKind.TV }
                    val shows = client
                        .get("/api/library/${tvLib.id.value}") { withSession(session) }
                        .body<TvShowsResponse>()
                        .tvShows
                    val show = shows.first { it.name == "The Pitt" }
                    show.id.value.contains(':') shouldBe false

                    val showDetail = awaitValue("The Pitt seasons") {
                        client
                            .get("/api/media/${show.id.value}") { withSession(session) }
                            .body<TvShowResponse>()
                            .takeIf { it.seasons.isNotEmpty() }
                    }
                    val season = showDetail.seasons.first()
                    season.id.value.contains(':') shouldBe false

                    val seasonDetail = awaitValue("The Pitt episodes") {
                        client
                            .get("/api/media/${season.id.value}") { withSession(session) }
                            .body<SeasonResponse>()
                            .takeIf { it.episodes.isNotEmpty() }
                    }
                    val episode = seasonDetail.episodes.first()
                    episode.id.value.contains(':') shouldBe false
                    // FK-shaped fields point at the public ids of the parents.
                    episode.showId shouldBe show.id
                    episode.seasonId shouldBe season.id
                }
            }
        },
    )
