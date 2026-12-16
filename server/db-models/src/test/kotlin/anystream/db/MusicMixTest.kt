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
package anystream.db

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private val now = Instant.parse("2026-01-01T20:00:00Z")

private fun candidate(
    id: String,
    artist: String,
    isOwnArtist: Boolean = false,
    sharesGenre: Boolean = false,
    lastHeardAt: Instant? = null,
) = MixCandidate(
    track = MusicTrack(MetadataId(id), id, artist, MetadataId("$artist-album"), artist, mediaLinkId = MediaLinkId(id)),
    artistId = MetadataId(artist),
    isOwnArtist = isOwnArtist,
    sharesGenre = sharesGenre,
    lastHeardAt = lastHeardAt,
)

private fun mix(
    others: List<MixCandidate>,
    size: Int = 50,
    seed: Int = 1,
): List<MusicTrack> = createMix(candidate("first", "own", isOwnArtist = true), others, size, now, Random(seed))

class MusicMixTest :
    FunSpec({
        test("related tracks come before the rest, and nothing twice") {
            val related = List(30) { candidate("related-$it", "artist-$it", sharesGenre = true) }
            val others = List(100) { candidate("other-$it", "artist-$it") }
            val tracks = mix(others + related).map { it.id.value }
            tracks shouldHaveSize 50
            tracks.shouldBeUnique()
            tracks.first() shouldBe "first"
            tracks.drop(1).take(30) shouldContainExactlyInAnyOrder related.map { it.track.id.value }
        }

        test("an artist plays at most three times in a row") {
            val own = List(30) { candidate("own-$it", "own", isOwnArtist = true) }
            val others = List(30) { candidate("other-$it", "other") }
            mix(own + others, size = 40)
                .windowed(4)
                .none { run -> run.map(MusicTrack::artist).distinct().size == 1 } shouldBe true
        }

        test("what was just heard comes later") {
            val heard = List(20) { candidate("heard-$it", "a-$it", sharesGenre = true, lastHeardAt = now - 2.hours) }
            val fresh = List(20) { candidate("fresh-$it", "b-$it", sharesGenre = true) }
            val tracks = mix(heard + fresh, size = 21).map { it.id.value }
            tracks.count { it.startsWith("fresh") } shouldBeGreaterThan 14
        }

        test("a tiny library is played completely") {
            mix(emptyList()).map { it.id.value } shouldBe listOf("first")
            mix(List(6) { candidate("own-$it", "own", isOwnArtist = true) }) shouldHaveSize 7
        }

        test("the same random numbers make the same mix") {
            val others = List(100) { candidate("$it", "artist-${it % 20}") }
            mix(others) shouldBe mix(others)
            (mix(others) == mix(others, seed = 2)) shouldBe false
        }
    })
