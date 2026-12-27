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

import anystream.db.SettingsDao
import anystream.settings.Setting
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.util.toMap
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlin.io.path.writeBytes

private fun result(
    fileId: Int,
    release: String,
    extra: String = "",
) = """{"id":"1","type":"subtitle","attributes":{"language":"en","release":"$release","download_count":$fileId$extra,""" +
    """"votes":4,"files":[{"file_id":$fileId,"cd_number":1,"file_name":"file-$fileId"}]}}"""

class OpenSubtitlesTest :
    FunSpec({
        val movie = SubtitleQuery("eng", "Movie.2020.1080p.WEB-DL.x264-GROUP.mkv", "Movie", 2020, hash = "00ff", tmdbId = 7)

        class Fixture(
            val values: MutableMap<String, String> = mutableMapOf("subtitles.opensubtitles_key" to "key"),
            handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        ) {
            val requests = mutableListOf<HttpRequestData>()
            private val engine = MockEngine { request ->
                requests.add(request)
                handler(request)
            }
            val provider = OpenSubtitles(
                http = HttpClient(engine),
                settings = mockk<SettingsDao> {
                    coEvery { get(any<Setting<String>>()) } answers
                        { values[arg<Setting<String>>(0).key].orEmpty() }
                },
            )
        }

        test("a movie is searched by its id, hash and language, and the best subtitle comes first") {
            val fixture = Fixture {
                val entries = listOf(
                    result(900, "Movie.2020.BluRay"),
                    result(5, "Movie.2020.1080p.WEB-DL.x264-GROUP"),
                    result(999, "Movie.2020.1080p.WEB-DL.x264-GROUP", ""","ai_translated":true"""),
                    result(1, "Other", ""","moviehash_match":true,"hearing_impaired":true"""),
                    """{"id":"2","attributes":{"language":"en","files":[{"file_id":1},{"file_id":2}]}}""",
                )
                respond("""{"total_pages":1,"data":[${entries.joinToString()}]}""")
            }
            val subtitles = fixture.provider.search(movie)
            subtitles.map { it.fileId } shouldContainExactly listOf("1", "5", "900", "999")
            subtitles.first().run {
                isExactMatch shouldBe true
                isHearingImpaired shouldBe true
                language shouldBe "eng"
            }
            val request = fixture.requests.single()
            request.headers["Api-Key"] shouldBe "key"
            request.headers[HttpHeaders.UserAgent] shouldBe "AnyStream v1.0"
            request.url.parameters
                .toMap()
                .mapValues { it.value.single() } shouldContainExactly
                mapOf("languages" to "en", "moviehash" to "00ff", "order_by" to "download_count", "tmdb_id" to "7")
            // Others are redirected, which costs a request.
            request.url.parameters
                .names()
                .toList()
                .let { it shouldBe it.sorted() }
        }

        test("episodes are searched by the show with season and episode") {
            val fixture = Fixture { respond("""{"data":[]}""") }
            fixture.provider.search(movie.copy(tmdbId = null, imdbId = "tt0012345", season = 2, episode = 3, hash = null)).shouldBeEmpty()
            fixture.requests
                .single()
                .url.parameters
                .toMap()
                .mapValues { it.value.single() } shouldContainExactly
                mapOf(
                    "episode_number" to "3",
                    "languages" to "en",
                    "order_by" to "download_count",
                    "parent_imdb_id" to "12345",
                    "season_number" to "2",
                )
        }

        test("a download only uses the account when there is one, and signs in again when the token is rejected") {
            var logins = 0
            val fixture = Fixture { request ->
                when (request.url.encodedPath.substringAfterLast('/')) {
                    "login" -> {
                        logins++
                        respond("""{"token":"token-$logins","status":200}""")
                    }

                    "download" -> {
                        if (request.headers[HttpHeaders.Authorization] == "Bearer token-1") {
                            respond("{}", HttpStatusCode.Unauthorized)
                        } else {
                            respond("""{"link":"https://files.invalid/1.srt","remaining":3}""")
                        }
                    }

                    else -> {
                        respond("content")
                    }
                }
            }
            fixture.provider.download("1").decodeToString() shouldBe "content"
            logins shouldBe 0
            fixture.requests.last().run {
                url.host shouldBe "files.invalid"
                headers["Api-Key"] shouldBe null
            }

            fixture.values += mapOf("subtitles.opensubtitles_user" to "user", "subtitles.opensubtitles_password" to "password")
            fixture.provider.download("1").decodeToString() shouldBe "content"
            fixture.provider.download("1").decodeToString() shouldBe "content"
            logins shouldBe 2
            fixture.requests.last { it.url.encodedPath.endsWith("download") }.run {
                headers[HttpHeaders.Authorization] shouldBe "Bearer token-2"
                body.toByteArray().decodeToString() shouldBe """{"file_id":1,"sub_format":"srt"}"""
            }
        }

        test("limits and errors are explained") {
            suspend fun failure(
                status: HttpStatusCode,
                body: String = "",
            ) = shouldThrow<SubtitleProviderException> { Fixture { respond(body, status) }.provider.download("1") }

            failure(HttpStatusCode.NotAcceptable, """{"remaining":-1,"message":"no","reset_time":"5 hours"}""").run {
                message shouldContain "download limit on OpenSubtitles. Try again in 5 hours."
                isLimit shouldBe true
            }
            failure(HttpStatusCode.Forbidden, "<html>").message shouldContain "API key"
            failure(HttpStatusCode.Unauthorized).message shouldContain "API key"
            failure(HttpStatusCode.TooManyRequests).message shouldContain "too many requests"
            failure(HttpStatusCode.BadGateway, "<html>").message shouldContain "unavailable"
            failure(HttpStatusCode.OK, "<html>").message shouldContain "unexpected response"
            failure(HttpStatusCode.OK, "{}").message shouldContain "didn't send"
            shouldThrow<SubtitleProviderException> { Fixture { throw IOException() }.provider.search(movie) }
                .message shouldContain "Couldn't reach"

            val fixture = Fixture(mutableMapOf()) { error("Nothing may be sent") }
            shouldThrow<SubtitleProviderException> { fixture.provider.search(movie) }.message shouldContain "API key"
            fixture.requests.shouldBeEmpty()
        }

        test("the hash is the size with both ends of the file") {
            val file = tempdir().toPath().resolve("video.mkv")
            file.writeBytes(ByteArray(200_000))
            findMovieHash(file) shouldBe "0000000000030d40"
            file.writeBytes(
                ByteArray(200_000).also {
                    it[0] = 1
                    it[100_000] = 9
                    it[199_999] = -1
                },
            )
            findMovieHash(file) shouldBe "ff00000000030d41"
            file.writeBytes(ByteArray(1000))
            findMovieHash(file) shouldBe null
            findMovieHash(file.resolveSibling("missing")) shouldBe null
        }
    })
