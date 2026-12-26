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
import anystream.models.MetadataId
import anystream.models.api.ActivityKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

class BackgroundFailureDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ BackgroundFailureDao(db) })

        suspend fun addVideo(name: String): MediaLinkId {
            library.addMovie(name)
            return MediaLinkDao(db).findByMetadataId(MetadataId(name), ContentAccess.All).single().id
        }

        suspend fun find(kind: ActivityKind = ActivityKind.PREVIEWS) = dao.find(kind).map { it.mediaLinkId }

        test("the last failure of each file and kind is kept") {
            val (a, b) = listOf("a", "b").map { addVideo(it) }
            dao.save(ActivityKind.PREVIEWS, a, "1-1", "first", Instant.fromEpochSeconds(1)) shouldBe true
            dao.save(ActivityKind.PREVIEWS, b, "1-1", null, Instant.fromEpochSeconds(2)) shouldBe true
            dao.save(ActivityKind.MARKERS, a, "1-1", null) shouldBe true
            dao.save(ActivityKind.PREVIEWS, a, "1-1", "second", Instant.fromEpochSeconds(3)) shouldBe false
            dao.save(ActivityKind.PREVIEWS, MediaLinkId("removed"), "1-1", null) shouldBe false
            find() shouldBe listOf(a, b)
            dao.find(ActivityKind.PREVIEWS).first().run {
                message shouldBe "second"
                failedAt shouldBe Instant.fromEpochSeconds(3)
                filePath shouldBe "/media/$a"
                libraryName.shouldNotBeNull()
            }
            dao.save(ActivityKind.PREVIEWS, a, "2-2", "third") shouldBe true

            dao.delete(ActivityKind.PREVIEWS, listOf(a))
            find() shouldBe listOf(b)
            find(ActivityKind.MARKERS) shouldBe listOf(a)
            find(ActivityKind.LOUDNESS).shouldBeEmpty()
        }

        test("files that changed, are missing or were removed didn't fail any more") {
            val id = addVideo("a")
            dao.save(ActivityKind.PREVIEWS, id, "100-2000", null)
            db.execute("UPDATE media_link SET size_bytes = 100, modified_at = 2000")
            find() shouldBe listOf(id)
            db.execute("UPDATE media_link SET size_bytes = 101")
            find().shouldBeEmpty()
            db.execute("UPDATE media_link SET size_bytes = 100, missing_since = 1")
            find().shouldBeEmpty()
            db.execute("DELETE FROM media_link")
            dao.findIds(ActivityKind.PREVIEWS).shouldBeEmpty()
        }
    })
