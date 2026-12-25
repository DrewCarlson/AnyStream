/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.service.torrent

import anystream.models.api.TorrentProblem
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import java.io.IOException

private const val LINK = "magnet:?xt=urn:btih:$NEW_HASH&dn=Movie"

class TorrentsTest :
    FunSpec({
        suspend fun problemOf(request: suspend () -> Unit): TorrentProblem = shouldThrow<TorrentException> { request() }.problem

        test("torrents and their files are listed") {
            val torrents = FakeQBittorrent().connect()
            torrents.getAll().single().hash shouldBe KNOWN_HASH
            torrents.getFiles(KNOWN_HASH.uppercase()).single().name shouldBe "Movie.mkv"
        }

        test("a torrent is added once, and the folder is left to qBittorrent") {
            val server = FakeQBittorrent()
            val torrents = server.connect()
            torrents.add(" $LINK ")
            val (action, form) = server.changes.single()
            action shouldBe "torrents/add"
            form shouldContain LINK
            form shouldNotContain "savepath"

            problemOf { torrents.add("magnet:?xt=urn:btih:${KNOWN_HASH.uppercase()}") } shouldBe TorrentProblem.ALREADY_ADDED
            server.changes.size shouldBe 1
        }

        test("only a magnet link can be added") {
            val server = FakeQBittorrent()
            val torrents = server.connect()
            listOf("", "https://example.com/file.torrent", "magnet:?dn=Movie", "$LINK\nhttp://localhost/").forEach {
                withClue(it) { problemOf { torrents.add(it) } shouldBe TorrentProblem.INVALID_MAGNET_LINK }
            }
            server.changes.shouldBeEmpty()
        }

        test("a torrent is paused, resumed and deleted") {
            val server = FakeQBittorrent()
            val torrents = server.connect()
            torrents.pause(KNOWN_HASH)
            torrents.resume(KNOWN_HASH)
            torrents.delete(KNOWN_HASH, deleteFiles = true)
            server.changes.toList() shouldBe listOf(
                "torrents/stop" to "hashes=$KNOWN_HASH",
                "torrents/start" to "hashes=$KNOWN_HASH",
                "torrents/delete" to "hashes=$KNOWN_HASH&deleteFiles=true",
            )
        }

        test("an unknown torrent isn't changed, and neither are all of them") {
            val server = FakeQBittorrent()
            val torrents = server.connect()
            listOf("all", "$KNOWN_HASH|$NEW_HASH", NEW_HASH).forEach { hash ->
                withClue(hash) {
                    problemOf { torrents.pause(hash) } shouldBe TorrentProblem.NOT_FOUND
                    problemOf { torrents.delete(hash, deleteFiles = true) } shouldBe TorrentProblem.NOT_FOUND
                    problemOf { torrents.getFiles(hash) } shouldBe TorrentProblem.NOT_FOUND
                }
            }
            server.changes.shouldBeEmpty()
        }

        test("the reason is known when qBittorrent can't be asked") {
            problemOf { Torrents(null).getAll() } shouldBe TorrentProblem.NOT_CONFIGURED
            problemOf { FakeQBittorrent().connect(password = "wrong").getAll() } shouldBe TorrentProblem.LOGIN_REFUSED
            problemOf { torrentsOf(MockEngine { throw IOException("Connection refused") }).getAll() } shouldBe TorrentProblem.UNREACHABLE
            val website = MockEngine { respond("<html></html>", headers = headersOf(HttpHeaders.ContentType, "text/html")) }
            problemOf { torrentsOf(website).getAll() } shouldBe TorrentProblem.UNEXPECTED_ANSWER
        }
    })
