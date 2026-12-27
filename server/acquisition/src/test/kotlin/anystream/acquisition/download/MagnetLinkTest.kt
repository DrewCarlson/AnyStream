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

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

private const val HASH = "0123456789abcdef0123456789abcdef01234567"
private const val OTHER_HASH = "89abcdef0123456789abcdef0123456789abcdef"

class MagnetLinkTest :
    FunSpec({
        test("the hash is found in every way it can be written") {
            listOf(
                "magnet:?xt=urn:btih:$HASH",
                "MAGNET:?dn=Movie&xt=urn:btih:${HASH.uppercase()}&tr=udp%3A%2F%2Ftracker.test",
                "magnet:?xt.1=urn%3Abtih%3A$HASH",
                "magnet:?xt=urn:btih:AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH",
                "magnet:?xt=urn:btmh:1220$HASH${"0".repeat(24)}",
            ).forEach { withClue(it) { findMagnetHashes(it) shouldBe setOf(HASH) } }
        }

        test("a link for both versions of the protocol has two hashes") {
            val link = "magnet:?xt=urn:btih:$HASH&xt=urn:btmh:1220$OTHER_HASH${"0".repeat(24)}"
            findMagnetHashes(link) shouldBe setOf(HASH, OTHER_HASH)
        }

        test("anything else has none") {
            listOf(
                "",
                HASH,
                "magnet:?xt=urn:btih:123",
                "magnet:?xt=urn:sha1:$HASH",
                "https://example.com/?xt=urn:btih:$HASH",
                "magnet:?xt=urn:btih:$HASH&dn=two words",
            ).forEach { withClue(it) { findMagnetHashes(it).shouldBeEmpty() } }
        }
    })
