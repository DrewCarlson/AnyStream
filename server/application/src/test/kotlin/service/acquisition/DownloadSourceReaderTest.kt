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
package anystream.service.acquisition

import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.util.PublicHttp
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.encoding.Base64

private const val LINK = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Some+Movie+2020"
private val TORRENT = "d8:announce19:http://tracker.test4:infod4:name5:Movieee".encodeToByteArray()
private val NZB = """<?xml version="1.0"?><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb"></nzb>""".encodeToByteArray()

class DownloadSourceReaderTest :
    FunSpec({
        val http = PublicHttp {
            HttpClient(
                MockEngine { request ->
                    when (request.url.encodedPath) {
                        "/file.torrent" -> respond(TORRENT)
                        "/file.nzb" -> respond(NZB)
                        "/magnet" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, LINK))
                        "/bad-magnet" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "magnet:?dn=Movie"))
                        "/login" -> respond("<html></html>")
                        "/large.nzb" -> respond(NZB + ByteArray(MAX_DOWNLOAD_FILE_BYTES))
                        else -> respond("", HttpStatusCode.NotFound)
                    }
                },
            )
        }
        val reader = DownloadSourceReader(http)

        suspend fun read(
            link: String? = null,
            file: ByteArray? = null,
            fileName: String? = null,
        ) = reader.read(link, file?.let(Base64::encode), fileName)

        test("a magnet link is used as it is, with its name") {
            val added = read(link = " $LINK ")
            added.source.magnetLink shouldBe LINK
            added.name shouldBe "Some Movie 2020"
        }

        test("files are recognized by their content") {
            read(file = TORRENT, fileName = """C:\files\Movie.2020.torrent""").run {
                source.torrentFile shouldBe TORRENT
                name shouldBe "Movie.2020"
            }
            read(file = NZB, fileName = "Movie.torrent").source.nzbFile shouldBe NZB
            read(file = NZB).name.shouldBeNull()
        }

        test("a password in the name is neither cut nor seen as a folder") {
            val long = "Movie.".repeat(50)
            read(file = NZB, fileName = "$long{{pass/word}}.nzb").name shouldBe long.take(200) + "{{pass/word}}"
            read(file = NZB, fileName = """C:\files\Movie{{a\b}}.nzb""").name shouldBe """Movie{{a\b}}"""
        }

        test("an address is loaded, and can lead to a magnet link") {
            read(link = "https://site.test/file.torrent?key=secret").source.torrentFile shouldBe TORRENT
            read(link = "https://site.test/file.nzb").source.nzbFile.shouldNotBeNull() shouldBe NZB
            read(link = "https://site.test/magnet").source.magnetLink shouldBe LINK
        }

        test("files can have up to 32 MB") {
            // Without Base64, which would take most of the memory that the tests have.
            readUpload(NZB.copyOf(MAX_DOWNLOAD_FILE_BYTES))?.nzbFile?.size shouldBe MAX_DOWNLOAD_FILE_BYTES
            shouldThrow<ClientDownloadsException> { readUpload(NZB.copyOf(MAX_DOWNLOAD_FILE_BYTES + 1)) }.problem shouldBe
                ClientDownloadsProblem.FILE_TOO_LARGE
            shouldThrow<ClientDownloadsException> { read(link = "https://site.test/large.nzb") }.problem shouldBe
                ClientDownloadsProblem.NOT_LOADED
        }

        test("everything else is refused") {
            listOf(
                "",
                "Movie",
                "ftp://site.test/file.torrent",
                "magnet:?dn=Movie",
                "$LINK\nhttp://localhost/",
                "https://site.test/login",
                "https://site.test/bad-magnet",
            ).forEach {
                withClue(it) {
                    shouldThrow<ClientDownloadsException> { read(link = it) }.problem shouldBe ClientDownloadsProblem.INVALID_SOURCE
                }
            }
            // The address can be right, but nothing answers there.
            shouldThrow<ClientDownloadsException> { read(link = "https://site.test/missing") }.problem shouldBe
                ClientDownloadsProblem.NOT_LOADED
            listOf("", "MZ", "d", "<html><body></body></html>", "do it").forEach {
                withClue(it) {
                    shouldThrow<ClientDownloadsException> { read(file = it.encodeToByteArray()) }.problem shouldBe
                        ClientDownloadsProblem.INVALID_SOURCE
                }
            }
            val both = shouldThrow<ClientDownloadsException> { read(link = LINK, file = TORRENT) }
            both.problem shouldBe ClientDownloadsProblem.INVALID_SOURCE
        }
    })
