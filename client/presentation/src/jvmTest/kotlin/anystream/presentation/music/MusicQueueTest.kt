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
package anystream.presentation.music

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlin.random.Random

internal fun track(id: String) =
    MusicTrack(
        id = MetadataId(id),
        title = id,
        artist = "Artist",
        albumId = MetadataId("album"),
        album = "Album",
        mediaLinkId = MediaLinkId("link-$id"),
    )

private val tracks = listOf("a", "b", "c", "d").map(::track)

private fun MusicQueue.upcoming(): List<String> = generateSequence(this) { it.next }.map { it.current.title }.toList()

class MusicQueueTest :
    FunSpec({
        test("tracks play in their order from the chosen one until the end") {
            val queue = MusicQueue.of(tracks, startIndex = 2)
            queue.upcoming() shouldContainExactly listOf("c", "d")
            queue.previous?.current?.title shouldBe "b"
            MusicQueue.of(tracks).previous shouldBe null
            MusicQueue.of(tracks, startIndex = 3).following shouldBe null
        }

        test("repeating everything goes around in both directions") {
            val queue = MusicQueue.of(tracks, startIndex = 3).copy(repeat = RepeatMode.ALL)
            queue.following?.current?.title shouldBe "a"
            queue.next
                ?.previous
                ?.current
                ?.title shouldBe "d"
        }

        test("a repeated track plays again by itself, but can be skipped") {
            val queue = MusicQueue.of(tracks).copy(repeat = RepeatMode.ONE)
            queue.following?.current?.title shouldBe "a"
            queue.next?.current?.title shouldBe "b"
        }

        test("shuffling keeps the current track and plays every other one once") {
            repeat(20) { seed ->
                val shuffled = MusicQueue.of(tracks, startIndex = 1).withShuffle(true, Random(seed))
                shuffled.current.title shouldBe "b"
                shuffled.upcoming() shouldContainExactlyInAnyOrder listOf("a", "b", "c", "d")
                // The album goes on after the track that plays when it is turned off.
                val ordered = shuffled.next!!.withShuffle(false)
                ordered.current shouldBe shuffled.next!!.current
                ordered.upcoming() shouldContainExactly listOf("a", "b", "c", "d").dropWhile { it != ordered.current.title }
            }
        }

        test("a queue of one track") {
            val queue = MusicQueue.shuffled(tracks.take(1))
            queue.next shouldBe null
            queue
                .copy(repeat = RepeatMode.ALL)
                .following
                ?.current
                ?.title shouldBe "a"
        }
    })
