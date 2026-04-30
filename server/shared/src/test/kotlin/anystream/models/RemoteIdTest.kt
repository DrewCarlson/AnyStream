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
package anystream.models

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class RemoteIdTest :
    FunSpec({

        test("parses a movie remote id") {
            val parsed = RemoteId.parse("wire:movie:12345")
            parsed.shouldNotBeNull()
            parsed.provider shouldBe "wire"
            parsed.kind shouldBe MediaKind.MOVIE
            parsed.id shouldBe "12345"
            parsed.extras.shouldBeNull()
        }

        test("parses a tv-show-only remote id") {
            val parsed = RemoteId.parse("wire:tv:1399")
            parsed.shouldNotBeNull()
            parsed.provider shouldBe "wire"
            parsed.kind shouldBe MediaKind.TV
            parsed.id shouldBe "1399"
            parsed.extras.shouldBeNull()
        }

        test("parses a tv remote id with season") {
            val parsed = RemoteId.parse("wire:tv:1399-2")
            parsed.shouldNotBeNull()
            parsed.id shouldBe "1399"
            val extras = parsed.extras.shouldBeInstanceOf<RemoteIdExtras.TvShowExtras>()
            extras.seasonNumber shouldBe 2
            extras.episodeNumber.shouldBeNull()
        }

        test("parses a tv remote id with season and episode") {
            val parsed = RemoteId.parse("wire:tv:1399-1-3")
            parsed.shouldNotBeNull()
            parsed.id shouldBe "1399"
            val extras = parsed.extras.shouldBeInstanceOf<RemoteIdExtras.TvShowExtras>()
            extras.seasonNumber shouldBe 1
            extras.episodeNumber shouldBe 3
        }

        test("preserves dashes inside the provider id portion when peeling tv suffixes") {
            // The base id contains a non-numeric segment, so peeling should stop before it.
            val parsed = RemoteId.parse("wire:tv:abc-99-2-3")
            parsed.shouldNotBeNull()
            parsed.id shouldBe "abc-99"
            val extras = parsed.extras.shouldBeInstanceOf<RemoteIdExtras.TvShowExtras>()
            extras.seasonNumber shouldBe 2
            extras.episodeNumber shouldBe 3
        }

        test("returns null for blank input") {
            RemoteId.parse("").shouldBeNull()
        }

        test("returns null when the provider segment is missing") {
            RemoteId.parse(":MOVIE:1").shouldBeNull()
        }

        test("returns null when the kind segment is missing") {
            RemoteId.parse("wire::1").shouldBeNull()
        }

        test("returns null when the id segment is missing") {
            RemoteId.parse("wire:movie:").shouldBeNull()
        }

        test("returns null for an unknown media kind") {
            RemoteId.parse("wire:NOT_A_KIND:1").shouldBeNull()
        }

        test("returns null when the canonical form has too many top-level segments") {
            RemoteId.parse("wire:movie:1:2").shouldBeNull()
        }

        test("parseOrThrow throws on malformed input") {
            shouldThrow<IllegalArgumentException> { RemoteId.parseOrThrow("garbage") }
        }

        test("format round-trips for every shape") {
            val cases = listOf(
                "wire:movie:42",
                "wire:tv:1399",
                "wire:tv:1399-2",
                "wire:tv:1399-1-3",
                "wire:tv:abc-99-2-3",
            )
            for (input in cases) {
                val parsed = RemoteId.parseOrThrow(input)
                parsed.format() shouldBe input
                // round-trip via format -> parse -> format
                RemoteId.parseOrThrow(parsed.format()).format() shouldBe input
            }
        }

        test("kind segment is case-insensitive on input and normalises to lowercase") {
            val upper = RemoteId.parseOrThrow("wire:MOVIE:42")
            upper.canonical shouldBe "wire:movie:42"
            upper.kind shouldBe MediaKind.MOVIE

            val tvUpper = RemoteId.parseOrThrow("wire:TV:1399-1-3")
            tvUpper.canonical shouldBe "wire:tv:1399-1-3"
            tvUpper.kind shouldBe MediaKind.TV
        }

        test("equality is structural over the canonical string") {
            val a = RemoteId.parseOrThrow("wire:tv:1399-1-3")
            val b = RemoteId.parseOrThrow("wire:tv:1399-1-3")
            a shouldBe b
        }
    })
