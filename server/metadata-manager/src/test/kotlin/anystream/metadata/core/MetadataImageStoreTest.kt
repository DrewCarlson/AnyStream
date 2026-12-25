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
import anystream.util.RemovedFiles
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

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
            resolved.path shouldBe path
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

            val resolved = store.get(seasonId, ImageType.POSTER).shouldNotBeNull().path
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
            store.get(metadataId, ImageType.POSTER)?.path shouldBe second

            delay(5)
            save("first") shouldBe first
            store.get(metadataId, ImageType.POSTER)?.path shouldBe first
            db.fetchCount(METADATA_IMAGE) shouldBe 2
        }

        test("a chosen picture is shown, then the one next to the files, then the newest of the provider") {
            val id = MetadataId("wire:movie:79")
            seedMetadata(id)

            suspend fun save(
                content: String,
                source: ProviderId,
            ): String {
                delay(5)
                store.save(id, ImageType.POSTER, ProviderImageBytes(content.toByteArray(), "image/png"), source, content)
                return MetadataImageStore.sha256Hex(content.toByteArray())
            }

            suspend fun shown() = store.get(id, ImageType.POSTER)?.hash

            val uploaded = save("uploaded", USER_IMAGE)
            shown() shouldBe null
            store.existingTypes(listOf(id)) shouldBe emptyMap()
            val local = save("local", LOCAL_IMAGE)
            store.existingTypes(listOf(id)) shouldBe emptyMap()
            val provided = save("provided", ProviderId("wire"))
            store.existingTypes(listOf(id)) shouldBe mapOf(id to setOf(ImageType.POSTER))
            shown() shouldBe local

            store.select(id, ImageType.POSTER, uploaded) shouldBe true
            save("newer", ProviderId("wire"))
            shown() shouldBe uploaded
            store.select(id, ImageType.POSTER, "unknown") shouldBe false
            store.select(id, ImageType.BACKDROP, provided) shouldBe false
            shown() shouldBe uploaded
            store.select(id, ImageType.POSTER, provided) shouldBe true
            shown() shouldBe provided
            store.findAll(id).count { it.isSelected } shouldBe 1

            store.select(id, ImageType.POSTER, null) shouldBe true
            shown() shouldBe local
            store.removeLocal(store.get(id, ImageType.POSTER).shouldNotBeNull())
            store.get(id, ImageType.POSTER, local) shouldBe null
            shown() shouldBe MetadataImageStore.sha256Hex("newer".toByteArray())
            // Choosing an older one of the provider doesn't make it the newest.
            save("provided", USER_IMAGE)
            shown() shouldBe MetadataImageStore.sha256Hex("newer".toByteArray())
        }

        test("a picture next to the files and the same one of a provider don't replace each other") {
            val id = MetadataId("wire:movie:81")
            seedMetadata(id)
            val picture = ProviderImageBytes(byteArrayOf(1), "image/png")
            val wire = ProviderId("wire")
            store.save(id, ImageType.POSTER, picture, LOCAL_IMAGE, "/movies/a/poster.png")
            store.existingTypes(listOf(id)) shouldBe emptyMap()
            store.save(id, ImageType.POSTER, picture, wire, "https://x")
            store.existingTypes(listOf(id)) shouldBe mapOf(id to setOf(ImageType.POSTER))
            store.save(id, ImageType.POSTER, picture, LOCAL_IMAGE, "/movies/b/poster.png")

            val image = store.findLocal("/movies/b").single()
            image.source shouldBe wire
            image.sourceUrl shouldBe "https://x"
            store.removeLocal(image)
            val left = store.get(id, ImageType.POSTER).shouldNotBeNull()
            left.source shouldBe wire
            left.localPath shouldBe null
            left.path.deleteExisting()
            store.existingTypes(listOf(id)) shouldBe emptyMap()
        }

        test("a chosen picture stays when its file next to the title is gone") {
            val id = MetadataId("wire:movie:80")
            seedMetadata(id)
            store.save(id, ImageType.POSTER, ProviderImageBytes(byteArrayOf(1), "image/png"), LOCAL_IMAGE, "/movies/a/poster.png")
            val image = store.findLocal("/movies/a").single()
            store.findLocal("/movies/ab") shouldBe emptyList()
            store.select(id, ImageType.POSTER, image.hash)
            store.removeLocal(image)
            store.get(id, ImageType.POSTER).shouldNotBeNull().source shouldBe USER_IMAGE
            store.findLocal("/movies/a") shouldBe emptyList()
        }

        test("files of deleted titles and pictures are removed, others stay") {
            val kept = MetadataId("000000000000000000000001")
            val deleted = MetadataId("000000000000000000000002")
            listOf(kept, deleted).forEach { seedMetadata(it) }

            fun Path.makeOld() = setLastModifiedTime(FileTime.fromMillis((Clock.System.now() - 2.days).toEpochMilliseconds()))

            suspend fun save(
                id: MetadataId,
                content: String,
                source: ProviderId = ProviderId("wire"),
            ): Path =
                store
                    .save(id, ImageType.POSTER, ProviderImageBytes(content.toByteArray(), "image/jpeg"), source, null)
                    .shouldBeInstanceOf<WorkerOutcome.Success<Path>>()
                    .value
                    .apply { makeOld() }

            fun Path.addSibling(name: String): Path =
                resolveSibling(name).apply {
                    writeText("12")
                    makeOld()
                }

            suspend fun removeUnused() = store.removeUnused(Clock.System.now() - 1.days, allowsMany = false)

            val shown = save(kept, "shown")
            val scaled = shown.addSibling("${shown.nameWithoutExtension}-300.jpg")
            val uploaded = save(kept, "uploaded", USER_IMAGE)
            val forgotten = save(kept, "forgotten")
            val unfinished = shown.addSibling("${shown.nameWithoutExtension}123.tmp")
            val unknown = shown.addSibling("notes.jpg")
            val old = save(deleted, "old")
            val oldScaled = old.addSibling("${old.nameWithoutExtension}-180.png")
            db
                .deleteFrom(METADATA_IMAGE)
                .where(METADATA_IMAGE.CONTENT_HASH.eq(forgotten.nameWithoutExtension))
                .execute()
            db.deleteFrom(METADATA).where(METADATA.ID.eq(deleted)).execute()
            val recent = forgotten.resolveSibling("${"a".repeat(64)}.jpg").apply { writeText("recent") }
            // Not in the folder where the server would look for it.
            val misplaced = fs.getPath("/data/metadata/zz/$deleted/poster/${old.fileName}").apply {
                parent.createDirectories()
                writeText("misplaced")
                makeOld()
            }

            removeUnused() shouldBe RemovedFiles(4, "forgotten".length + 2L + "old".length + 2L)
            listOf(forgotten, unfinished, old, oldScaled, old.parent.parent).filter { it.exists() } shouldBe emptyList()
            listOf(shown, scaled, uploaded, unknown, recent, misplaced).filterNot { it.exists() } shouldBe emptyList()
            removeUnused() shouldBe RemovedFiles()
        }
    })
