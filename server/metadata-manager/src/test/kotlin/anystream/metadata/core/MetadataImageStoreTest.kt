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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_IMAGE
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.time.Clock

class MetadataImageStoreTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val store by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })

        suspend fun seedMetadata(id: MetadataId) {
            val now = Clock.System.now()
            db
                .insertInto(METADATA)
                .set(METADATA.ID, id)
                .set(METADATA.TITLE, "Test")
                .set(METADATA.OVERVIEW, "")
                .set(METADATA.CREATED_AT, now)
                .set(METADATA.UPDATED_AT, now)
                .set(METADATA.MEDIA_KIND, MediaKind.MOVIE)
                .set(METADATA.MEDIA_TYPE, MediaType.MOVIE)
                .set(METADATA.METADATA_REVISION, 1)
                .executeAsync()
                .await()
        }

        test("save writes content-hash addressed file and inserts metadata_image row") {
            val metadataId = MetadataId("wire:movie:77")
            seedMetadata(metadataId)

            val bytes = "hello".toByteArray()
            val outcome = store.save(
                metadataId = metadataId,
                imageType = ImageType.POSTER,
                bytes = ProviderImageBytes(bytes, "image/jpeg", width = 200, height = 300),
                source = ProviderId("wire"),
                sourceUrl = "https://example/poster.jpg",
            )
            val path = outcome.shouldBeInstanceOf<WorkerOutcome.Success<java.nio.file.Path>>().value
            path.exists() shouldBe true
            path.readBytes().contentEquals(bytes) shouldBe true

            val expectedHash = MetadataImageStore.sha256Hex(bytes)
            path.toString().endsWith("$expectedHash.jpg") shouldBe true

            val row = db
                .select(
                    METADATA_IMAGE.CONTENT_HASH,
                    METADATA_IMAGE.MIME_TYPE,
                    METADATA_IMAGE.WIDTH,
                    METADATA_IMAGE.HEIGHT,
                    METADATA_IMAGE.SOURCE,
                    METADATA_IMAGE.SOURCE_URL,
                    METADATA_IMAGE.BYTES,
                ).from(METADATA_IMAGE)
                .where(METADATA_IMAGE.METADATA_ID.eq(metadataId))
                .and(METADATA_IMAGE.IMAGE_TYPE.eq("POSTER"))
                .fetchAsync()
                .await()
                .first()
            row.value1() shouldBe expectedHash
            row.value2() shouldBe "image/jpeg"
            row.value3() shouldBe 200
            row.value4() shouldBe 300
            row.value5() shouldBe "wire"
            row.value6() shouldBe "https://example/poster.jpg"
            row.value7() shouldBe bytes.size

            val resolved = store.get(metadataId, ImageType.POSTER).shouldNotBeNull()
            resolved.toString() shouldBe path.toString()
        }

        test("save and get use the per-record metadataId in the disk path so child records resolve correctly") {
            // Regression: writes for season / episode images previously used
            // their parent show id for the disk path while [get] reads by
            // the per-record id, so the file existed but the lookup looked
            // in the wrong directory and returned null. Verify that saving
            // under one id and immediately reading it back agrees.
            val seasonId = MetadataId("wire:tv:99-1")
            seedMetadata(seasonId)

            val bytes = "season-poster".toByteArray()
            store
                .save(
                    metadataId = seasonId,
                    imageType = ImageType.POSTER,
                    bytes = ProviderImageBytes(bytes, "image/jpeg"),
                    source = ProviderId("wire"),
                    sourceUrl = "https://example/season.jpg",
                ).shouldBeInstanceOf<WorkerOutcome.Success<java.nio.file.Path>>()

            val resolved = store.get(seasonId, ImageType.POSTER).shouldNotBeNull()
            resolved.exists() shouldBe true
            resolved.readBytes().contentEquals(bytes) shouldBe true
            // Path is sharded: metadata/{xx}/{metadataId}/{imageType}/...
            // where xx is the last two chars of the id.
            val expectedBucket = pathBucketFor(seasonId.value)
            resolved.toString() shouldContain "/metadata/$expectedBucket/${seasonId.value}/poster/"
        }

        test("fetching the same image again makes it the newest one") {
            val metadataId = MetadataId("wire:movie:78")
            seedMetadata(metadataId)

            suspend fun save(content: String) =
                store
                    .save(
                        metadataId = metadataId,
                        imageType = ImageType.POSTER,
                        bytes = ProviderImageBytes(content.toByteArray(), "image/jpeg"),
                        source = ProviderId("wire"),
                        sourceUrl = "https://example/$content.jpg",
                    ).shouldBeInstanceOf<WorkerOutcome.Success<java.nio.file.Path>>()
                    .value

            val first = save("first")
            delay(5)
            val second = save("second")
            store.get(metadataId, ImageType.POSTER) shouldBe second

            delay(5)
            save("first") shouldBe first
            store.get(metadataId, ImageType.POSTER) shouldBe first
            db.fetchCount(METADATA_IMAGE) shouldBe 2
        }
    })
