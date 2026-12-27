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
package anystream.acquisition.provider

import anystream.acquisition.download.findMagnetHashes
import anystream.acquisition.download.findTorrentFileHashes
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private const val HASH = "0123456789abcdef0123456789abcdef01234567"
private const val LONG_HASH = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

private val NO_HOSTS = HostCheck { false }

class MagnetLinksTest :
    FunSpec({
        test("hashes, name and public trackers stay") {
            val link = "magnet:?xt=urn:btih:$HASH&dn=Some+Movie+%26+More&tr=udp%3A%2F%2Ftracker.test%3A1337%2Fannounce" +
                "&tr.2=https%3A%2F%2Fother.test%2Fkey%2Fannounce"
            cleanMagnetLink(link, NO_HOSTS) shouldBe "magnet:?xt=urn:btih:$HASH&dn=Some%20Movie%20%26%20More" +
                "&tr=udp%3A%2F%2Ftracker.test%3A1337%2Fannounce&tr=https%3A%2F%2Fother.test%2Fkey%2Fannounce"
            val both = "magnet:?xt=urn:btih:$HASH&xt=urn:btmh:1220$LONG_HASH"
            findMagnetHashes(cleanMagnetLink(both, NO_HOSTS)!!) shouldBe findMagnetHashes(both)
        }

        test("addresses that the client would load or that are inside a network are left out") {
            val clean = "magnet:?xt=urn:btih:$HASH"
            listOf(
                "xs=http://192.168.1.1/file.torrent",
                "as=http://router/file",
                "ws=http://10.0.0.1/file",
                "x.pe=127.0.0.1:80",
                "tr=http://192.168.1.1/announce",
                "tr=http://[::1]/announce",
                "tr=http://2130706433/announce",
                "tr=http://0x7f.0x1/announce",
                "tr=http://localhost:8080/announce",
                "tr=http://nas.local/announce",
                "tr=http://router.lan./announce",
                "tr=file:///etc/passwd",
                "tr=udp",
            ).forEach { withClue(it) { cleanMagnetLink("$clean&$it", NO_HOSTS) shouldBe clean } }
        }

        test("links without a torrent aren't links") {
            listOf("", "magnet:?dn=Movie", "magnet:?xt=urn:btih:123", "https://site.test/$HASH").forEach {
                withClue(it) { cleanMagnetLink(it, NO_HOSTS).shouldBeNull() }
            }
        }

        test("a topic can't bring further parameters") {
            for (more in listOf("%26tr%3Dhttp%3A%2F%2F192.168.1.1%2Fa", "%26ws%3Dhttp%3A%2F%2F10.0.0.1%2Ffile", "%26dn%3Dother")) {
                withClue(more) {
                    val cleaned = cleanMagnetLink("magnet:?xt=urn:btih:$HASH$more&xt=urn:btih:$HASH", NO_HOSTS)
                    cleaned shouldBe "magnet:?xt=urn:btih:$HASH"
                    cleanMagnetLink("magnet:?xt=urn:btih:$HASH$more", NO_HOSTS).shouldBeNull()
                }
            }
        }

        test("trackers whose names lead into the own network are left out") {
            val hosts = HostCheck { it == "192.168.1.1.nip.test" }
            val link = "magnet:?xt=urn:btih:$HASH&tr=http://192.168.1.1.nip.test/a&tr=http://fritz.box/a&tr=http://tracker.test/a"
            cleanMagnetLink(link, hosts) shouldBe "magnet:?xt=urn:btih:$HASH&tr=http%3A%2F%2Ftracker.test%2Fa"
        }

        test("a torrent file only keeps public trackers, and stays the same torrent") {
            fun text(value: String) = "${value.length}:$value"
            val info = "d6:lengthi5e4:name5:movie12:piece lengthi16384e6:pieces20:${"x".repeat(20)}e"
            val lists = "ll${text(
                "http://10.0.0.1/a",
            )}${text("http://a.test/a")}el${text("http://nas.local/a")}el${text("udp://b.test:80")}ee"
            val file =
                "d8:announce${text("http://192.168.1.1/a")}13:announce-list${lists}7:comment2:hi9:httpseedsl${text("http://10.0.0.1/")}e" +
                    "4:info${info}5:nodesll8:10.0.0.1i80eee8:url-list${text("http://10.0.0.1/file")}e"
            val cleaned = cleanTorrentFile(file.encodeToByteArray(), NO_HOSTS)!!
            cleaned.decodeToString() shouldBe "d8:announce${text("http://a.test/a")}13:announce-list" +
                "ll${text("http://a.test/a")}el${text("udp://b.test:80")}ee7:comment2:hi4:info${info}e"
            findTorrentFileHashes(cleaned) shouldBe findTorrentFileHashes(file.encodeToByteArray())
            cleanTorrentFile("d4:info${info}e".encodeToByteArray(), NO_HOSTS)?.decodeToString() shouldBe "d4:info${info}e"
            listOf("", "d", "d8:announce1:ae", "d4:info${info}ex").forEach {
                withClue(it) { cleanTorrentFile(it.encodeToByteArray(), NO_HOSTS).shouldBeNull() }
            }
        }
    })
