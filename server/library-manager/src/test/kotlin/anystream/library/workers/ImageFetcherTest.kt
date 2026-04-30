package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_IMAGE
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.PendingImageDownload
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.Stage
import kotlin.time.Duration
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.future.await
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.time.Clock

private class StubImageProvider(
    override val id: ProviderId = ProviderId("wire"),
    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE),
    private val bytes: ByteArray,
    private val mimeType: String = "image/jpeg",
) : MetadataProvider {
    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        WorkerOutcome.Success(emptyList())

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        WorkerOutcome.Failure.ProviderFailure(providerId = id.value)

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> =
        WorkerOutcome.Success(ProviderImageBytes(bytes, mimeType))
}

class ImageFetcherTest : FunSpec({

    val db by bindTestDatabase()
    val fs by bindFileSystem()
    val store by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })

    test("FETCH_IMAGE job triggers provider fetch and stores content-hash addressed file")
        .config(timeout = Duration.parse("10s")) {
            val metadataId = MetadataId("wire:MOVIE:42")
            val now = Clock.System.now()
            db.insertInto(METADATA)
                .set(METADATA.ID, metadataId)
                .set(METADATA.TITLE, "Test")
                .set(METADATA.OVERVIEW, "")
                .set(METADATA.CREATED_AT, now)
                .set(METADATA.UPDATED_AT, now)
                .set(METADATA.MEDIA_KIND, MediaKind.MOVIE)
                .set(METADATA.MEDIA_TYPE, MediaType.MOVIE)
                .set(METADATA.METADATA_REVISION, 1)
                .executeAsync()
                .await()

            val bytes = "fake-poster-bytes".toByteArray()
            val provider = StubImageProvider(bytes = bytes)
            val chain = ProviderChain(listOf(provider))

            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val fetcher = ImageFetcher(chain = chain, imageStore = store, queue = queue)

            val pending = PendingImageDownload(
                metadataId = metadataId,
                rootMetadataId = metadataId,
                source = ProviderImageSource(
                    remoteUrl = "https://x/poster.jpg",
                    imageType = ImageType.POSTER,
                ),
            )
            val payload = MetadataRefresher.encodePending(pending)

            queue.submit(
                NewJobRow(
                    stage = Stage.FETCH_IMAGE,
                    targetKind = TargetKind.METADATA,
                    targetId = metadataId.value,
                    targetPath = "/metadata/${metadataId.value}",
                    payload = payload,
                    nextAttemptAt = 0,
                ),
            )
            val claimed = queue.claimNext(Stage.FETCH_IMAGE, "test")!!
            val outcome = fetcher.run(claimed)
            outcome.shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

            // metadata_image row exists
            val hash = MetadataImageStore.sha256Hex(bytes)
            val row = db
                .select(METADATA_IMAGE.CONTENT_HASH, METADATA_IMAGE.SOURCE_URL)
                .from(METADATA_IMAGE)
                .where(METADATA_IMAGE.METADATA_ID.eq(metadataId))
                .fetchAsync()
                .await()
                .first()
            row.value1() shouldBe hash
            row.value2() shouldBe "https://x/poster.jpg"

            // File exists at content-hash path
            val resolved = store.get(metadataId, ImageType.POSTER)!!
            resolved.exists() shouldBe true
            resolved.readBytes().contentEquals(bytes) shouldBe true
        }

    test("missing payload returns ParserFailure")
        .config(timeout = Duration.parse("10s")) {
            val provider = StubImageProvider(bytes = ByteArray(0))
            val chain = ProviderChain(listOf(provider))
            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val fetcher = ImageFetcher(chain = chain, imageStore = store, queue = queue)

            queue.submit(
                NewJobRow(
                    stage = Stage.FETCH_IMAGE,
                    targetKind = TargetKind.METADATA,
                    targetId = "x",
                    targetPath = "/metadata/x",
                    payload = null,
                    nextAttemptAt = 0,
                ),
            )
            val claimed = queue.claimNext(Stage.FETCH_IMAGE, "test")!!
            fetcher.run(claimed).shouldBeInstanceOf<WorkerOutcome.Failure.ParserFailure>()
        }
})
