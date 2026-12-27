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
package anystream.acquisition.download

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.security.MessageDigest

private const val V1 = "0123456789abcdef0123456789abcdef01234567"
private const val V2 = "89abcdef0123456789abcdef0123456789abcdef0123456789abcdef01234567"

class TorrentHashesTest :
    FunSpec({
        fun hash(
            algorithm: String,
            text: String,
        ) = MessageDigest
            .getInstance(algorithm)
            .digest(text.encodeToByteArray())
            .toHexString()
            .take(40)

        test("hashes of magnet links") {
            findMagnetHashes("magnet:?dn=Movie&xt=urn:btih:${V1.uppercase()}") shouldBe setOf(V1)
            findMagnetHashes("magnet:?xt=urn:btih:$V1&xt=urn:btmh:1220$V2") shouldBe setOf(V1, V2.take(40))
            // The same number with 32 characters.
            findMagnetHashes("magnet:?xt=urn:btih:AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH") shouldBe setOf(V1)
            findMagnetHashes("magnet:?dn=Movie").shouldBeEmpty()
            findMagnetHashes("magnet:?xt=urn:btih:$V1\nmagnet:?xt=urn:btih:$V1").shouldBeEmpty()
            findMagnetHashes("https://example.test/?xt=urn:btih:$V1").shouldBeEmpty()
        }

        test("hashes that clients know a torrent by") {
            parseTorrentHash(V1.uppercase()) shouldBe V1
            parseTorrentHash(V2) shouldBe V2.take(40)
            parseTorrentHash("all").shouldBeNull()
            parseTorrentHash("$V1|$V1").shouldBeNull()
        }

        test("hashes of torrent files") {
            val old = "d4:name5:Movie6:pieces3:abce"
            findTorrentFileHashes("d4:info${old}e".encodeToByteArray()) shouldBe setOf(hash("SHA-1", old))
            val new = "d9:file treed1:adee12:meta versioni2ee"
            findTorrentFileHashes("d1:ali1e2:xxe4:info${new}e".encodeToByteArray()) shouldBe setOf(hash("SHA-256", new))
            val both = "d12:meta versioni2e6:pieces3:abce"
            findTorrentFileHashes("d4:info${both}e".encodeToByteArray()) shouldBe setOf(hash("SHA-1", both), hash("SHA-256", both))
        }

        test("the name in a torrent file") {
            findTorrentFileName("d4:infod4:name5:Movie6:pieces3:abcee".encodeToByteArray()) shouldBe "Movie"
            findTorrentFileName("d4:infod6:pieces3:abcee".encodeToByteArray()).shouldBeNull()
            findTorrentFileName("<html></html>".encodeToByteArray()).shouldBeNull()
        }

        test("broken torrent files") {
            val texts = listOf(
                "",
                "<html></html>",
                "d4:infod6:pieces3:abce",
                "d4:infod6:pieces99:abcee",
                "d4:info999999999999:e",
                "d1:a" + "l".repeat(100_000),
                "d3:fooi1ee",
                "d4:infoi1ee",
            )
            texts.forEach { findTorrentFileHashes(it.encodeToByteArray()).shouldBeEmpty() }
        }
    })
