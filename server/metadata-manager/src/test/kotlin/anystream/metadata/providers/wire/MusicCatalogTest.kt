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
package anystream.metadata.providers.wire

import anystream.models.api.MusicMatch
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import wire.client.WireApiClient
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private const val RELEASE_ID = "11111111-1111-1111-1111-111111111111"
private const val ALBUM_ID = "22222222-2222-2222-2222-222222222222"
private const val ARTIST_ID = "33333333-3333-3333-3333-333333333333"

private const val ALBUM = """{
    "musicBrainzId": "$ALBUM_ID",
    "title": "Album",
    "artists": [{"artist": {"musicBrainzId": "$ARTIST_ID", "name": "Artist"}, "name": "Artist"}],
    "year": 1999,
    "genres": ["hip hop", "Rock 'n' roll", "r&b"],
    "pictures": [
        {"type": "BackCover", "url": "https://coverartarchive.org/back.jpg", "source": {"provider": "coverartarchive"}},
        {
            "type": "Cover",
            "url": "https://coverartarchive.org/front.jpg",
            "thumbnailUrl": "https://coverartarchive.org/front-500.jpg",
            "source": {"provider": "coverartarchive"}
        }
    ]
}"""

private const val ARTIST = """{
    "musicBrainzId": "$ARTIST_ID",
    "name": "Artist",
    "biographies": [{"text": "A band.", "language": "en", "source": {"provider": "wikidata", "license": "CC0-1.0"}}],
    "pictures": [
        {
            "type": "Photo",
            "url": "https://upload.wikimedia.org/artist.jpg",
            "source": {
                "provider": "wikimediacommons",
                "url": "https://commons.wikimedia.org/wiki/File:Artist.jpg",
                "license": "CC-BY-SA-3.0",
                "licenseUrl": "https://creativecommons.org/licenses/by-sa/3.0",
                "author": "Bob"
            }
        }
    ]
}"""

private fun searchAlbum(score: Double) = """{"results": [{"album": {"musicBrainzId": "$ALBUM_ID", "title": "Album"}, "score": $score}]}"""

private fun searchArtist(score: Double) = """{"results": [{"musicBrainzId": "$ARTIST_ID", "name": "Artist", "score": $score}]}"""

class MusicCatalogTest :
    FunSpec({
        val answers = mutableMapOf<String, String>()
        val requests = mutableListOf<HttpRequestData>()
        var failure: HttpStatusCode? = null
        val http = HttpClient(
            MockEngine { request ->
                requests += request
                val answer = answers[request.url.encodedPath]
                respond(
                    content = answer.orEmpty(),
                    status = failure ?: if (answer == null) HttpStatusCode.NotFound else HttpStatusCode.OK,
                    headers = headersOf(
                        HttpHeaders.ContentType to listOf("application/json"),
                        HttpHeaders.RetryAfter to listOf("20"),
                    ),
                )
            },
        )
        val catalog = MusicCatalog(WireApiClient(http.config { defaultRequest { url("https://wire.test") } }), http)

        beforeTest {
            failure = null
            requests.clear()
            answers.clear()
            answers["/music/album/$ALBUM_ID"] = ALBUM
            answers["/music/artist/$ARTIST_ID"] = ARTIST
            answers["/music/release/$RELEASE_ID"] =
                """{"musicBrainzId": "$RELEASE_ID", "title": "Album", "album": {"musicBrainzId": "$ALBUM_ID", "title": "Album"}}"""
            answers["/music/album/search"] = searchAlbum(score = 0.9)
            answers["/music/artist/search"] = searchArtist(score = 0.9)
        }

        val query = AlbumQuery("Album", "Artist", year = 1999, trackCount = 10)
        val album = FoundAlbum(
            id = ALBUM_ID,
            artistId = ARTIST_ID,
            description = null,
            year = 1999,
            genres = listOf("Hip Hop", "Rock 'n' Roll", "R&B"),
            cover = FoundPicture("https://coverartarchive.org/front-500.jpg", credit = null),
            title = "Album",
            artist = "Artist",
        )

        test("an album is found by the id in its tags without a search") {
            catalog.findAlbum(query.copy(releaseId = RELEASE_ID)) shouldBe album
            requests.none { it.url.encodedPath.endsWith("/search") } shouldBe true
        }

        test("an album without a valid id is found by its names") {
            catalog.findAlbum(query.copy(releaseId = "../artist")) shouldBe album
            requests shouldHaveSize 2
            requests.first().url.parameters.run {
                listOf("title", "artist", "year", "trackCount").map(::get) shouldBe listOf("Album", "Artist", "1999", "10")
            }
        }

        test("everything that a search finds can be chosen") {
            answers["/music/album/search"] = searchAlbum(score = 0.1)
            answers["/music/artist/search"] = searchArtist(score = 0.1)
            catalog.searchAlbums("Album", "") shouldBe listOf(MusicMatch(ALBUM_ID, "Album"))
            catalog.searchArtists("Artist") shouldBe listOf(MusicMatch(ARTIST_ID, "Artist"))
        }

        test("the covers of all editions can be chosen, each once") {
            fun edition(id: String) =
                """{"musicBrainzId": "$id", "title": "Album", "pictures": [{
                    "type": "Cover",
                    "url": "https://coverartarchive.org/release/$id/front",
                    "thumbnailUrl": "https://coverartarchive.org/release/$id/front-500",
                    "source": {"provider": "coverartarchive"}
                }]}"""
            answers["/music/album/$ALBUM_ID"] = ALBUM
                .replace("org/front.jpg", "org/release/first/1.jpg")
                .replace("\"year\": 1999,", "\"year\": 1999, \"releases\": [${edition("first")}, ${edition("second")}],")
            catalog.findCovers(ALBUM_ID).map { it.remoteUrl to it.thumbnailUrl } shouldBe listOf(
                "https://coverartarchive.org/release/first/1.jpg" to "https://coverartarchive.org/front-500.jpg",
                "https://coverartarchive.org/release/second/front" to "https://coverartarchive.org/release/second/front-500",
            )
        }

        test("only a picture of the same artist can be chosen") {
            catalog
                .findArtistPictures(ARTIST_ID, "artist")
                .single()
                .credit
                ?.startsWith("Bob") shouldBe true
            catalog.findArtistPictures(ARTIST_ID, "Somebody else") shouldBe emptyList()
        }

        test("various artists are nobody") {
            answers["/music/album/$ALBUM_ID"] = ALBUM.replace(ARTIST_ID, "89ad4ac3-39f7-470e-963a-56509c546377")
            catalog.getAlbum(ALBUM_ID)?.artistId shouldBe null
        }

        test("uncertain results are left alone") {
            answers["/music/album/search"] = searchAlbum(score = 0.8)
            answers["/music/artist/search"] = searchArtist(score = 0.8)
            catalog.findAlbum(query) shouldBe null
            catalog.findArtist("Artist") shouldBe null
        }

        test("a picture of an artist has its credit") {
            val artist = catalog.findArtist("Artist")
            artist?.biography shouldBe "A band."
            artist?.picture shouldBe FoundPicture(
                url = "https://upload.wikimedia.org/artist.jpg",
                credit = "Bob, https://commons.wikimedia.org/wiki/File:Artist.jpg " +
                    "(CC-BY-SA-3.0, https://creativecommons.org/licenses/by-sa/3.0)",
            )
        }

        test("an album that is still loaded or a failing server is no missing one") {
            failure = HttpStatusCode.Accepted
            shouldThrow<MusicNotReadyException> { catalog.findAlbum(query) }.retryAfter shouldBe 20.seconds
            failure = HttpStatusCode.InternalServerError
            shouldThrow<MusicNotReadyException> { catalog.findAlbum(query) }.retryAfter shouldBe 1.hours
            shouldThrow<MusicNotReadyException> { catalog.getArtist(ARTIST_ID) }
            failure = HttpStatusCode.BadRequest
            shouldThrow<ResponseException> { catalog.findAlbum(query) }
        }
    })
