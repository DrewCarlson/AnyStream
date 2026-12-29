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
package anystream.presentation.music

import anystream.client.MusicQueueStore
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private class RecordingStore : SessionDataStore {
    val values = mutableMapOf<String, String>()
    val writes = mutableListOf<String>()

    override fun read(key: String): String? = values[key]

    override fun write(
        key: String,
        value: String,
    ) {
        writes += key
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }
}

class MusicQueueKeeperTest :
    FunSpec({
        val queue = MusicQueue.of(listOf("a", "b").map(::track))

        test("the queue is written when it changes, and the position now and then") {
            val data = RecordingStore()
            val session = SessionManager(data).apply { writeUser(UserPublic(UserId("a"), "a", "a")) }
            val store = MusicQueueStore(data, session)
            val keeper = MusicQueueKeeper(store)
            keeper.restore() shouldBe null
            data.writes.clear()

            keeper.update(queue, ZERO)
            data.writes shouldContainExactly listOf("MUSIC_POSITION", "MUSIC_QUEUE")
            data.writes.clear()
            (1..40).forEach { keeper.update(queue, it.seconds) }
            data.writes shouldContainExactly listOf("MUSIC_POSITION", "MUSIC_POSITION")
            MusicQueueKeeper(store).restore() shouldBe (queue to 30.seconds)
            keeper.update(queue, 5.seconds)
            MusicQueueKeeper(store).restore() shouldBe (queue to 5.seconds)

            // Paused, so it doesn't change often.
            keeper.update(queue, 6.seconds, isPlaying = false)
            MusicQueueKeeper(store).restore() shouldBe (queue to 6.seconds)

            // What was restored is stored already.
            val next = MusicQueueKeeper(store)
            data.writes.clear()
            next.restore()?.let { (restored, position) -> next.update(restored, position) }
            data.writes.shouldBeEmpty()
            next.update(null, ZERO)
            store.read() shouldBe null
        }

        test("a book is found at its place, and written again when its speed changes") {
            val data = RecordingStore()
            val session = SessionManager(data).apply { writeUser(UserPublic(UserId("a"), "a", "a")) }
            val store = MusicQueueStore(data, session)
            val book = AudiobookResponse(
                book = Audiobook(MetadataId("book"), "Book", duration = 2.hours, addedAt = Instant.fromEpochSeconds(0)),
                parts = listOf(
                    AudiobookPart(MediaLinkId("one"), ZERO, 1.hours),
                    AudiobookPart(MediaLinkId("two"), 1.hours, 1.hours),
                ),
                overview = "Long",
            )
            val keeper = MusicQueueKeeper(store)
            keeper.update(queue, ZERO)
            data.writes.clear()
            keeper.update(null, 90.minutes, book = book)
            keeper.update(null, 90.minutes + 20.seconds, book = book)
            data.writes shouldContainExactly listOf("MUSIC_POSITION", "MUSIC_QUEUE", "MUSIC_POSITION")
            keeper.update(null, 90.minutes + 20.seconds, book = book.copy(speed = 2f))

            val next = MusicQueueKeeper(store)
            next.restore() shouldBe null
            next.update(null, ZERO)
            next.findLast()?.let { (last, position) ->
                last.queue.current.mediaLinkId shouldBe MediaLinkId("two")
                last.book shouldBe book.copy(speed = 2f, overview = null)
                position shouldBe 90.minutes + 20.seconds
            } shouldNotBe null
            keeper.clear()
            next.findLast() shouldBe null
        }
    })
