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

import anystream.client.StoredMusicQueue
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

/** From the current track to the end. */
private fun MusicQueue.titles(): List<String> = generateSequence(this) { it.next }.map { it.current.title }.toList()

private val new = listOf("x", "y").map(::track)

class MusicQueueTest :
    FunSpec({
        test("tracks play in their order from the chosen one until the end") {
            val queue = MusicQueue.of(tracks, startIndex = 2)
            queue.titles() shouldContainExactly listOf("c", "d")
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

        test("the user can go on with any track that is still to come") {
            val queue = MusicQueue.of(tracks, startIndex = 1).withShuffle(true, Random(1))
            queue.upcoming.map { it.value.title } shouldContainExactly queue.titles().drop(1)
            val chosen = queue.startingAt(queue.upcoming[1].index)!!
            chosen.current shouldBe queue.upcoming[1].value
            chosen.upcoming shouldContainExactly queue.upcoming.drop(2)
            MusicQueue.of(tracks, startIndex = 3).copy(repeat = RepeatMode.ALL).upcoming shouldBe emptyList()
        }

        test("shuffling keeps the current track and plays every other one once") {
            repeat(20) { seed ->
                val shuffled = MusicQueue.of(tracks, startIndex = 1).withShuffle(true, Random(seed))
                shuffled.current.title shouldBe "b"
                shuffled.titles() shouldContainExactlyInAnyOrder listOf("a", "b", "c", "d")
                // The album goes on after the track that plays when it is turned off.
                val ordered = shuffled.next!!.withShuffle(false)
                ordered.current shouldBe shuffled.next!!.current
                ordered.titles() shouldContainExactly listOf("a", "b", "c", "d").dropWhile { it != ordered.current.title }
            }
        }

        test("any track of the order can be chosen") {
            val queue = MusicQueue.of(tracks, startIndex = 2).withShuffle(true, Random(1))
            queue.playOrder.map { it.title } shouldContainExactly queue.titles()
            val last = queue.startingAt(3)!!
            last.current shouldBe queue.playOrder.last()
            last.next shouldBe null
            last.playOrder shouldBe queue.playOrder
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

        test("tracks are added after the current one or at the end") {
            val queue = MusicQueue.of(tracks, startIndex = 1)
            queue.playNext(new).titles() shouldContainExactly listOf("b", "x", "y", "c", "d")
            queue.append(new).titles() shouldContainExactly listOf("b", "c", "d", "x", "y")
            queue
                .playNext(new)
                .previous
                ?.current
                ?.title shouldBe "a"
            queue.playNext(tracks.take(2)).titles() shouldContainExactly listOf("b", "a", "b", "c", "d")

            val last = MusicQueue.of(tracks, startIndex = 3).copy(repeat = RepeatMode.ALL)
            last
                .append(new)
                .following
                ?.current
                ?.title shouldBe "x"
            last
                .copy(repeat = RepeatMode.ONE)
                .playNext(new)
                .following
                ?.current
                ?.title shouldBe "d"
        }

        test("added tracks are played where they were added while shuffled") {
            repeat(20) { seed ->
                val shuffled = MusicQueue.of(tracks, startIndex = 1).withShuffle(true, Random(seed)).next!!
                val rest = shuffled.titles().drop(1)
                val current = shuffled.current.title
                shuffled.playNext(new).titles() shouldContainExactly listOf(current, "x", "y") + rest
                shuffled.append(new).titles() shouldContainExactly listOf(current) + rest + listOf("x", "y")
                val ordered = shuffled.playNext(new).withShuffle(false)
                ordered.titles() shouldContainExactly listOf(current, "x", "y") + tracks.map { it.title }.takeLastWhile { it != current }
            }
        }

        test("tracks are removed, but never the current one") {
            val queue = MusicQueue.of(tracks, startIndex = 1)
            queue.without(0).titles() shouldContainExactly listOf("b", "c", "d")
            queue.without(0).previous shouldBe null
            queue.without(2).titles() shouldContainExactly listOf("b", "d")
            listOf(-1, 1, 4).forEach { queue.without(it) shouldBe queue }
            // Only one of the same tracks.
            queue.append(tracks.take(3)).without(2).titles() shouldContainExactly listOf("b", "d", "a", "b", "c")

            repeat(20) { seed ->
                val shuffled = queue.withShuffle(true, Random(seed)).next!!
                (0..3).forEach { index ->
                    val expected = shuffled.titles().filterIndexed { i, _ -> i == 0 || i != index - shuffled.position }
                    shuffled.without(index).titles() shouldContainExactly expected
                }
            }
        }

        test("moving a track never changes the current one") {
            val queues = listOf(false, true).flatMap { isShuffled ->
                (0..3).map { index -> MusicQueue.of(tracks).withShuffle(isShuffled, Random(1)).startingAt(index)!! }
            }
            queues.forEach { queue ->
                val before = queue.startingAt(0)!!.titles()
                for (from in 0..3) {
                    for (to in 0..3) {
                        val moved = queue.moved(from, to)
                        moved.current shouldBe queue.current
                        moved.startingAt(0)!!.titles() shouldContainExactly before.toMutableList().apply { add(to, removeAt(from)) }
                        if (queue.isShuffled) moved.withShuffle(false).startingAt(0)!!.titles() shouldContainExactly tracks.map { it.title }
                    }
                }
                queue.moved(0, 4) shouldBe queue
                queue.moved(-1, 0) shouldBe queue
            }
        }

        test("the upcoming tracks know their index") {
            val queue = MusicQueue.of(tracks, startIndex = 1).playNext(tracks.take(1))
            queue.upcoming.map { it.index to it.value.title } shouldContainExactly listOf(2 to "a", 3 to "c", 4 to "d")
            queue.startingAt(3)?.current?.title shouldBe "c"
            queue.startingAt(5) shouldBe null
            queue.endNote shouldBe null
            MusicQueue.of(tracks, startIndex = 3).endNote shouldBe "Nothing comes after this track"
        }

        test("a queue can be stored, a long one only around the current track") {
            val shuffled = MusicQueue.of(tracks).withShuffle(true, Random(3)).copy(repeat = RepeatMode.ALL)
            MusicQueue.of(shuffled.toStored()) shouldBe shuffled

            val long = MusicQueue.of((0..<2000).map { track("$it") })
            listOf(0 to 0, 50 to 0, 1000 to 900, 1999 to 1500).forEach { (index, first) ->
                val restored = MusicQueue.of(long.startingAt(index)!!.toStored())!!
                restored.current.title shouldBe "$index"
                restored.tracks.map { it.title } shouldContainExactly (first..<first + 500).map { "$it" }
            }
            val longShuffled = long.withShuffle(true, Random(1)).startingAt(700)!!
            val restored = MusicQueue.of(longShuffled.toStored())!!
            restored.titles() shouldContainExactly longShuffled.titles().take(400)
        }

        test("a stored queue that makes no sense is ignored") {
            listOf(
                StoredMusicQueue(emptyList(), emptyList(), 0),
                StoredMusicQueue(tracks, listOf(0, 1, 2, 3), 4),
                StoredMusicQueue(tracks, listOf(0, 1, 2), 0),
                StoredMusicQueue(tracks, listOf(0, 1, 1, 2), 0),
            ).forEach { MusicQueue.of(it) shouldBe null }
            MusicQueue.of(StoredMusicQueue(tracks, listOf(0, 1, 2, 3), 1, repeat = "SOMETIMES"))?.repeat shouldBe RepeatMode.OFF
        }
    })
