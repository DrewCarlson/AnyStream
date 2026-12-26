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

import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class DownloadConversionDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ DownloadConversionDao(db) })
        val quality = VideoQuality(720, 3_000_000)

        suspend fun addFile(movie: String): MediaLinkId =
            MediaLinkDao(db).findByMetadataId(library.addMovie(movie), ContentAccess.All).single().id

        test("the queue contains what is neither ready nor failed") {
            val user = library.addUser("user")
            val file = addFile("movie")
            val (first, second, third) = listOf("a", "b", "c").map { dao.insert(user, it, file, "1-1", quality) }
            dao.findNext(0) shouldBe (first to "/media/$file")
            dao.countQueued(user) shouldBe 3
            dao.countQueued(UserId("other")) shouldBe 0
            dao.findQueuedIds() shouldBe setOf(first.id, second.id, third.id)

            dao.markReady(first.id, 100) shouldBe true
            dao.markFailed(second.id, "Broken")
            dao.findNext(0)?.first shouldBe third
            dao.findNext(third.id) shouldBe null
            dao.findQueuedIds() shouldBe setOf(third.id)
            dao.findQueuedIds(lastId = third.id) shouldBe emptySet()
            dao.find(user, "a") shouldBe first.copy(sizeBytes = 100)
            dao.find(second.id)?.problem shouldBe "Broken"
            dao.findReadyIds() shouldBe setOf(first.id)
            dao.fetchUsedBytes() shouldBe 100

            dao.deleteReady()
            dao.findReadyIds().isEmpty() shouldBe true
            dao.findNext(0)?.first shouldBe third
        }

        test("an order with the same id replaces the old one, and ids are never used again") {
            val user = library.addUser("user")
            val file = addFile("movie")
            val first = dao.insert(user, "order", file, "1-1", quality)
            val second = dao.insert(user, "order", file, "2-2", quality)
            (second.id > first.id) shouldBe true
            dao.find(first.id) shouldBe null
            dao.markReady(first.id, 100) shouldBe false
            dao.delete(user, "order") shouldBe true
            dao.delete(user, "order") shouldBe false
            (dao.insert(user, "order", file, "2-2", quality).id > second.id) shouldBe true
        }

        test("the same request continues with the order that already waits") {
            val user = library.addUser("user")
            val file = addFile("movie")
            val first = dao.insert(user, "order", file, "1-1", quality)
            dao.insert(user, "order", file, "1-1", quality) shouldBe first
            dao.markFailed(first.id, "Broken")
            (dao.insert(user, "order", file, "1-1", quality).id > first.id) shouldBe true
        }

        test("ids from after a backup are not used again when it was restored") {
            val user = library.addUser("user")
            val file = addFile("movie")
            val now = Clock.System.now()
            val lost = dao.insert(user, "order", file, "1-1", quality, now)
            db.execute("DELETE FROM download_conversion")
            db.execute("DELETE FROM sqlite_sequence")
            (dao.insert(user, "order", file, "1-1", quality, now + 1.hours).id > lost.id) shouldBe true
        }

        test("orders end with their user or file, and when nobody asks for them") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            val (movie, removed) = listOf("movie", "removed").map { addFile(it) }
            val now = Clock.System.now()
            val kept = dao.insert(user, "kept", movie, "1-1", quality, now - 10.days)
            dao.insert(user, "old", movie, "1-1", quality, now - 8.days)
            dao.insert(user, "removed", removed, "1-1", quality)
            dao.insert(other, "kept", movie, "1-1", quality)
            dao.markUsed(kept.id, now - 1.hours)
            dao.deleteUnused(now - 7.days)
            MediaLinkDao(db).deleteById(removed)
            db.execute("DELETE FROM user WHERE id = 'other'")

            dao.findNext(0).shouldNotBeNull().first shouldBe kept
            dao.findNext(kept.id) shouldBe null
        }
    })
