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
import io.kotest.matchers.types.shouldBeInstanceOf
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
            db.insertInto(METADATA)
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
    })
