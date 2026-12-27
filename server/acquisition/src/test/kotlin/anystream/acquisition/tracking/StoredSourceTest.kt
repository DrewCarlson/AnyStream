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
package anystream.acquisition.tracking

import anystream.acquisition.provider.DownloadSource
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class StoredSourceTest :
    FunSpec({
        test("a source is the same after it was stored") {
            val torrent = "d4:infod4:name9:Movie.mkv6:pieces3:abcee".encodeToByteArray()
            val stored = ReversedSecrets.decryptSource(ReversedSecrets.encryptSource(DownloadSource.ofTorrentFile(torrent), null))
            stored.shouldNotBeNull().toSource()?.torrentFile shouldBe torrent

            val link = ReversedSecrets.encryptSource(DownloadSource.ofNzbLink("https://indexer.test/hidden"), "hidden")
            ReversedSecrets.decryptSource(link).shouldNotBeNull().run {
                toSource()?.nzbLink shouldBe "https://indexer.test/hidden"
                password shouldBe "hidden"
                toString() shouldNotContain "hidden"
            }
        }

        test("damaged ones aren't read") {
            ReversedSecrets.decryptSource("no JSON").shouldBeNull()
            ReversedSecrets.decryptSource("""{"torrentFile":"***"}""".reversed())?.toSource().shouldBeNull()
        }

        test("names of sources") {
            magnet(name = "Movie+2024%20%26%20more").findName() shouldBe "Movie 2024 & more"
            magnet(name = null).findName().shouldBeNull()
            DownloadSource.ofTorrentFile("d4:infod4:name9:Movie.mkv6:pieces3:abcee".encodeToByteArray()).findName() shouldBe "Movie.mkv"
            val nzb = """<nzb><head><meta type="password">x</meta><meta type="name">Movie &amp; more</meta></head></nzb>"""
            DownloadSource.ofNzbFile(nzb.encodeToByteArray()).findName() shouldBe "Movie & more"
            NZB.findHashes().shouldBeEmpty()
        }

        test("the password in a name") {
            findPassword("Movie{{secret}}") shouldBe "secret"
            findPassword("Movie").shouldBeNull()
            cleanReleaseTitle("Movie{{secret}}\n") shouldBe "Movie"
            cleanReleaseTitle("{{secret}}").shouldBeNull()
            findPassword("Movie password=secret") shouldBe "secret"
            cleanReleaseTitle("Movie password=secret") shouldBe "Movie"
        }

        test("a single file has no ending in the name of its release") {
            cleanReleaseTitle("Movie.2020.1080p-GROUP.mkv") shouldBe "Movie.2020.1080p-GROUP"
            cleanReleaseTitle("Movie.2020.1080p-GROUP") shouldBe "Movie.2020.1080p-GROUP"
            cleanReleaseTitle("Movie.2020") shouldBe "Movie.2020"
        }
    })
