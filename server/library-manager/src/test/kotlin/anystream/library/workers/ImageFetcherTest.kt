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
package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_IMAGE
import anystream.library.jobs.JobPayload
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testNotificationBus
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
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.future.await
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.time.Clock
import kotlin.time.Duration

private class StubImageProvider(
    override val id: ProviderId = ProviderId("wire"),
    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE),
    private val bytes: ByteArray,
    private val mimeType: String = "image/jpeg",
) : MetadataProvider {
    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> = WorkerOutcome.Success(emptyList())

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        WorkerOutcome.Failure.ProviderFailure(providerId = id.value)

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> =
        WorkerOutcome.Success(ProviderImageBytes(bytes, mimeType))
}

class ImageFetcherTest :
    FunSpec({

        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val store by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })

        test("FETCH_IMAGE job triggers provider fetch and stores content-hash addressed file")
            .config(timeout = Duration.parse("10s")) {
                val metadataId = MetadataId("wire:movie:42")
                val now = Clock.System.now()
                db
                    .insertInto(METADATA)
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
                val chain = ProviderChain(setOf(provider))

                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val fetcher = ImageFetcher(
                    chain = chain,
                    imageStore = store,
                    queue = queue,
                    notificationBus = testNotificationBus(),
                )

                val pending = PendingImageDownload(
                    metadataId = metadataId,
                    source = ProviderImageSource(
                        remoteUrl = "https://x/poster.jpg",
                        imageType = ImageType.POSTER,
                    ),
                )
                val payload = JobPayload.FetchImage(pending).encode()

                queue.submit(
                    testNewJobRow(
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
                val resolved = store.get(metadataId, ImageType.POSTER)!!.path
                resolved.exists() shouldBe true
                resolved.readBytes().contentEquals(bytes) shouldBe true
            }

        test("missing payload returns ParserFailure")
            .config(timeout = Duration.parse("10s")) {
                val provider = StubImageProvider(bytes = ByteArray(0))
                val chain = ProviderChain(setOf(provider))
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val fetcher = ImageFetcher(
                    chain = chain,
                    imageStore = store,
                    queue = queue,
                    notificationBus = testNotificationBus(),
                )

                queue.submit(
                    testNewJobRow(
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

        test("image fetch interrupted by shutdown: recoverStaleClaims unblocks the abandoned jobs")
            .config(timeout = Duration.parse("10s")) {
                // User-reported scenario: server killed mid-import; on restart most
                // images downloaded but a couple of posters / a backdrop were
                // missing. The cause is FETCH_IMAGE jobs that were CLAIMED (state
                // RUNNING) at the moment of shutdown — claim() only ever picks
                // PENDING rows, so without recovery they stay stranded.
                val metadataId = MetadataId("wire:movie:42")
                val now = Clock.System.now()
                db
                    .insertInto(METADATA)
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

                val provider = StubImageProvider(bytes = "fake-bytes".toByteArray())
                val chain = ProviderChain(setOf(provider))
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val fetcher = ImageFetcher(
                    chain = chain,
                    imageStore = store,
                    queue = queue,
                    notificationBus = testNotificationBus(),
                )

                // Three image jobs lined up, one per type. Mirrors what the
                // refresher would enqueue for a freshly-imported movie with
                // POSTER, BACKDROP, and BANNER assets.
                val pendings = listOf(ImageType.POSTER, ImageType.BACKDROP, ImageType.BANNER).map { type ->
                    PendingImageDownload(
                        metadataId = metadataId,
                        source = ProviderImageSource(
                            remoteUrl = "https://x/${type.name.lowercase()}.jpg",
                            imageType = type,
                        ),
                    )
                }
                pendings.forEach { p ->
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.FETCH_IMAGE,
                            targetKind = TargetKind.METADATA,
                            targetId = metadataId.value,
                            targetPath = "/metadata/${metadataId.value}",
                            payload = JobPayload.FetchImage(p).encode(),
                            nextAttemptAt = 0,
                        ),
                    )
                }

                // Drain one image normally (this one finished before the crash).
                val first = queue.claimNext(Stage.FETCH_IMAGE, "pre-crash")!!
                fetcher.run(first).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                queue.complete(first.row.id)

                // Claim the remaining two but never complete them — these are the
                // "two posters / one backdrop" that went missing in the user's
                // report because the server stopped between claim and complete.
                val abandoned1 = queue.claimNext(Stage.FETCH_IMAGE, "pre-crash")!!
                val abandoned2 = queue.claimNext(Stage.FETCH_IMAGE, "pre-crash")!!
                // Sanity: with two RUNNING and one PENDING already drained, no
                // further PENDING rows exist for this stage.
                queue.claimNext(Stage.FETCH_IMAGE, "pre-crash") shouldBe null
                jobDao.runningJobs().filter { it.stage == Stage.FETCH_IMAGE } shouldHaveSize 2

                // Restart: supervisor would call this before launching loops.
                val recovered = jobDao.recoverStaleClaims(now = System.currentTimeMillis())
                recovered shouldBe 2

                // The recovered rows are now PENDING and claimable again.
                jobDao.runningJobs().filter { it.stage == Stage.FETCH_IMAGE } shouldHaveSize 0

                val resumed = listOfNotNull(
                    queue.claimNext(Stage.FETCH_IMAGE, "post-restart"),
                    queue.claimNext(Stage.FETCH_IMAGE, "post-restart"),
                )
                resumed shouldHaveSize 2
                resumed.map { it.row.id }.toSet() shouldBe setOf(abandoned1.row.id, abandoned2.row.id)

                resumed.forEach { claimed ->
                    fetcher.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                    queue.complete(claimed.row.id)
                }

                // Every image type ends up persisted: nothing stranded.
                ImageType.entries
                    .filter { it in setOf(ImageType.POSTER, ImageType.BACKDROP, ImageType.BANNER) }
                    .forEach { type ->
                        val resolvedPath = store.get(metadataId, type)?.path
                        (resolvedPath?.exists() == true) shouldBe true
                    }
            }
    })
