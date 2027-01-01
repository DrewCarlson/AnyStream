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
package anystream.client

import anystream.client.api.InMemoryDataStore
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val tracks = listOf("a", "b").map {
    MusicTrack(MetadataId(it), it, "Artist", MetadataId("album"), "Album", duration = 3.minutes, mediaLinkId = MediaLinkId(it))
}

class MusicQueueStoreTest :
    FunSpec({
        val queue = StoredMusicQueue(tracks, order = listOf(1, 0), position = 1, isShuffled = true, repeat = "ALL")

        fun user(id: String) = UserPublic(UserId(id), id, id)

        class Fixture {
            val data = InMemoryDataStore()
            val session = SessionManager(data).apply { writeUser(user("a")) }
            val store = MusicQueueStore(data, session)
        }

        test("the queue and the position are kept") {
            Fixture().run {
                store.read() shouldBe null
                store.write(queue, 10.seconds)
                store.read() shouldBe (queue to 10.seconds)
                store.writePosition(25.seconds)
                MusicQueueStore(data, SessionManager(data)).read() shouldBe (queue to 25.seconds)
                store.clear()
                store.read() shouldBe null
            }
        }

        test("another user gets nothing, and it is deleted") {
            Fixture().run {
                store.write(queue, ZERO)
                session.writeUser(user("b"))
                store.read() shouldBe null
                session.writeUser(user("a"))
                store.read() shouldBe null
            }
        }

        test("what the user closed is only found by those who ask for the last one") {
            Fixture().run {
                store.close()
                store.readLast() shouldBe null
                store.write(queue, 10.seconds)
                store.readLast() shouldBe LastAudio(queue, book = null, position = 10.seconds)
                store.close()
                store.read() shouldBe null
                store.readLast() shouldBe LastAudio(queue, book = null, position = 10.seconds)
                session.writeUser(user("b"))
                store.readLast() shouldBe null
            }
        }

        test("a book replaces the music, but isn't music") {
            Fixture().run {
                val book =
                    AudiobookResponse(
                        Audiobook(MetadataId("book"), "Book", addedAt = Instant.fromEpochSeconds(0)),
                        emptyList(),
                        speed = 1.5f,
                    )
                store.write(queue, 10.seconds)
                store.writeBook(book, 3.minutes)
                store.read() shouldBe null
                store.writePosition(4.minutes)
                store.readLast() shouldBe LastAudio(queue = null, book, position = 4.minutes)
                session.clear()
                store.readLast() shouldBe null
            }
        }

        test("nothing is stored while nobody is signed in") {
            Fixture().run {
                session.clear()
                store.write(queue, 10.seconds)
                data.read("MUSIC_QUEUE") shouldBe null
                data.read("MUSIC_POSITION") shouldBe null
            }
        }

        test("damaged values are ignored") {
            Fixture().run {
                store.write(queue, 10.seconds)
                data.write("MUSIC_POSITION", "soon")
                store.read() shouldBe (queue to ZERO)
                val stored = data.read("MUSIC_QUEUE")!!
                listOf("", "[]", "null", "{}", stored.dropLast(20)).forEach { value ->
                    data.write("MUSIC_QUEUE", value)
                    store.read() shouldBe null
                }
            }
        }

        test("a queue that can't be stored doesn't leave the one before at its position") {
            var isFull = false
            val stored = InMemoryDataStore()
            val data = object : SessionDataStore by stored {
                override fun write(
                    key: String,
                    value: String,
                ) {
                    if (isFull && key == "MUSIC_QUEUE") throw IllegalStateException("QuotaExceededError")
                    stored.write(key, value)
                }
            }
            val session = SessionManager(data).apply { writeUser(user("a")) }
            val store = MusicQueueStore(data, session)
            store.write(queue, 10.seconds)
            isFull = true
            store.write(queue.copy(position = 0), 50.seconds)
            store.read() shouldBe null
            data.read("MUSIC_POSITION") shouldBe null
        }

        test("a full storage doesn't matter") {
            val full = object : SessionDataStore by InMemoryDataStore() {
                override fun write(
                    key: String,
                    value: String,
                ) {
                    if (key.startsWith("MUSIC")) throw IllegalStateException("QuotaExceededError")
                }
            }
            val session = SessionManager(full).apply { writeUser(user("a")) }
            MusicQueueStore(full, session).write(queue, ZERO)
        }
    })
