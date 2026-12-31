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

import anystream.commands.CommandAcceptance
import anystream.commands.LibraryCommand
import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.db.tables.references.METADATA
import anystream.library.CommandCoordinator
import anystream.library.NoOpPolicyResolver
import anystream.library.jobs.JobPayload
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testNotificationBus
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.MetadataMutation
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.SettingsLookup
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.ImageType
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.ProblemCode
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.util.ObjectId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.io.path.readBytes
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private class FakeSettings : SettingsLookup {
    override suspend fun refreshAiringLeadWindow() = 24.hours

    override suspend fun refreshAiringTrailWindow() = 6.hours

    override suspend fun refreshUnreleasedFarCadence() = 7.days

    override suspend fun refreshUnreleasedNearCadence() = 1.days

    override suspend fun refreshUnreleasedImminentCadence() = 1.hours

    override suspend fun refreshReleasedRecentCadence() = 7.days

    override suspend fun refreshReleasedOldCadence() = 90.days

    override suspend fun refreshEndedCadence() = 90.days
}

private class StubProvider(
    override val id: ProviderId = ProviderId("wire"),
    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE, MediaKind.TV),
    private val record: ProviderRecord,
) : MetadataProvider {
    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> = WorkerOutcome.Success(emptyList())

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = WorkerOutcome.Success(record)

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = WorkerOutcome.Failure.IoFailure()
}

class MetadataRefresherTest :
    FunSpec({

        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val imageStore by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })

        test("refresh on a movie metadata bumps revision and enqueues FETCH_IMAGE per image")
            .config(timeout = Duration.parse("10s")) {
                val remoteId = RemoteId.parseOrThrow("wire:movie:42")
                val metadataId = MetadataId(ObjectId.next())

                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = metadataId,
                        remoteId = remoteId.canonical,
                        title = "Stub",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                        metadataRevision = 1,
                        providerId = "wire",
                    ),
                )

                val image = ProviderImageSource(
                    remoteUrl = "https://x/poster.jpg",
                    imageType = ImageType.POSTER,
                )
                val record = ProviderRecord.Movie(
                    remoteId = remoteId,
                    title = "Refreshed Title",
                    releaseDate = now - 30.days,
                    images = listOf(image),
                )

                val cadence = RefreshCadence(FakeSettings())
                val writer = MetadataWriter(db, cadence)
                val provider = StubProvider(record = record)
                val core = CoreMetadataService(ProviderChain(setOf(provider)), writer)

                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)

                val refresher = MetadataRefresher(
                    coreMetadataService = core,
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = metadataId.value,
                        targetPath = "/metadata/${metadataId.value}",
                        payload = "{\"depth\":\"SELF_ONLY\"}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.REFRESH_METADATA, "test")!!
                val outcome = refresher.run(claimed)
                outcome.shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                // metadata_revision bumped
                val rev = db
                    .select(METADATA.METADATA_REVISION, METADATA.TITLE)
                    .from(METADATA)
                    .where(METADATA.ID.eq(metadataId))
                    .fetchAsync()
                    .await()
                    .first()
                rev.value1() shouldBe 2
                rev.value2() shouldBe "Refreshed Title"

                // A FETCH_IMAGE job should be in the queue
                val imageJob = queue.claimNext(Stage.FETCH_IMAGE, "test")
                imageJob shouldBe imageJob
                imageJob!!.row.targetId shouldBe metadataId.value
                imageJob.row.payload!!.contains("https://x/poster.jpg") shouldBe true
            }

        test("refresh skips FETCH_IMAGE for (metadataId, imageType) slots that already have bytes on disk")
            .config(timeout = Duration.parse("10s")) {
                // Cadence-driven re-refresh shouldn't re-fetch images whose
                // bytes are already persisted; the URL and hash are stable.
                val remoteId = RemoteId.parseOrThrow("wire:movie:777")
                val metadataId = MetadataId(ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = metadataId,
                        remoteId = remoteId.canonical,
                        title = "Stub",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                        metadataRevision = 1,
                        providerId = "wire",
                    ),
                )
                // Pre-populate the metadata_image row for POSTER so the
                // refresher's `imageStore.exists(...)` skip kicks in.
                imageStore
                    .save(
                        metadataId = metadataId,
                        imageType = ImageType.POSTER,
                        bytes = ProviderImageBytes(byteArrayOf(1, 2, 3), "image/jpeg"),
                        source = ProviderId("wire"),
                        sourceUrl = "https://x/poster.jpg",
                    ).shouldBeInstanceOf<WorkerOutcome.Success<java.nio.file.Path>>()

                val record = ProviderRecord.Movie(
                    remoteId = remoteId,
                    title = "Refreshed",
                    releaseDate = now - 30.days,
                    images = listOf(ProviderImageSource("https://x/poster.jpg", ImageType.POSTER)),
                )

                val cadence = RefreshCadence(FakeSettings())
                val writer = MetadataWriter(db, cadence)
                val provider = StubProvider(record = record)
                val core = CoreMetadataService(ProviderChain(setOf(provider)), writer)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val refresher = MetadataRefresher(
                    coreMetadataService = core,
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = metadataId.value,
                        targetPath = "/metadata/${metadataId.value}",
                        payload = "{\"depth\":\"SELF_ONLY\"}",
                        nextAttemptAt = 0,
                    ),
                )
                refresher
                    .run(queue.claimNext(Stage.REFRESH_METADATA, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                queue.claimNext(Stage.FETCH_IMAGE, "test").shouldBeNull()
            }

        test("refetching images fetches an image again that was fetched before")
            .config(timeout = Duration.parse("10s")) {
                val remoteId = RemoteId.parseOrThrow("wire:movie:777")
                val metadataId = MetadataId(ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = metadataId,
                        remoteId = remoteId.canonical,
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )

                suspend fun save(content: Byte) =
                    imageStore.save(
                        metadataId,
                        ImageType.POSTER,
                        ProviderImageBytes(byteArrayOf(content), "image/jpeg"),
                        ProviderId("wire"),
                        "https://x/poster.jpg",
                    )
                save(1)
                save(2)
                val image = ProviderImageSource("https://x/poster.jpg", ImageType.POSTER)
                val provider = object : MetadataProvider by StubProvider(
                    record = ProviderRecord.Movie(remoteId = remoteId, title = "Movie", images = listOf(image)),
                ) {
                    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> =
                        WorkerOutcome.Success(ProviderImageBytes(byteArrayOf(1), "image/jpeg"))
                }
                val chain = ProviderChain(setOf(provider))
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val refresher = MetadataRefresher(
                    coreMetadataService = CoreMetadataService(chain, MetadataWriter(db, RefreshCadence(FakeSettings()))),
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                CommandCoordinator(jobDao, NoOpPolicyResolver(), stubJobScopeResolver())
                    .submit(LibraryCommand.RefetchImages(MetadataTarget.Movie(metadataId)))
                    .shouldBeInstanceOf<CommandAcceptance.Accepted>()
                refresher
                    .run(queue.claimNext(Stage.REFRESH_METADATA, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                ImageFetcher(chain, imageStore, queue, testNotificationBus())
                    .run(queue.claimNext(Stage.FETCH_IMAGE, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                imageStore.get(metadataId, ImageType.POSTER)!!.path.readBytes() shouldBe byteArrayOf(1)
            }

        test("SELF_AND_DESCENDANTS on a show writes children inline and does not fan out per-child refresh jobs")
            .config(timeout = Duration.parse("10s")) {
                val showRemote = RemoteId.parseOrThrow("wire:tv:99")
                val seasonRemote = RemoteId.parseOrThrow("wire:tv:99-1")
                val episodeRemote = RemoteId.parseOrThrow("wire:tv:99-1-1")
                val showId = MetadataId(ObjectId.next())

                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = showId,
                        remoteId = showRemote.canonical,
                        title = "Show",
                        mediaKind = MediaKind.TV,
                        mediaType = MediaType.TV_SHOW,
                        createdAt = now,
                        updatedAt = now,
                        metadataRevision = 1,
                        providerId = "wire",
                    ),
                )

                val record = ProviderRecord.TvShow(
                    remoteId = showRemote,
                    title = "Show",
                    status = "Returning Series",
                    firstAirDate = now - 365.days,
                    seasons = listOf(
                        ProviderRecord.TvSeason(
                            remoteId = seasonRemote,
                            showRemoteId = showRemote,
                            seasonNumber = 1,
                            episodes = listOf(
                                ProviderRecord.TvEpisode(
                                    remoteId = episodeRemote,
                                    showRemoteId = showRemote,
                                    seasonNumber = 1,
                                    episodeNumber = 1,
                                    title = "Ep1",
                                ),
                            ),
                        ),
                    ),
                )

                val cadence = RefreshCadence(FakeSettings())
                val writer = MetadataWriter(db, cadence)
                val provider = StubProvider(record = record)
                val core = CoreMetadataService(ProviderChain(setOf(provider)), writer)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val refresher = MetadataRefresher(
                    coreMetadataService = core,
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = showId.value,
                        targetPath = "/metadata/${showId.value}",
                        payload = JobPayload.RefreshMetadata(RefreshDepth.SELF_AND_DESCENDANTS).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.REFRESH_METADATA, "test")!!
                refresher.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                // No per-child REFRESH_METADATA jobs are queued: the writer
                // already persisted the season + episode rows when the parent
                // fetch returned them, so re-fetching each individually would
                // be wasted provider chatter and queue volume.
                queue.claimNext(Stage.REFRESH_METADATA, "test").shouldBeNull()

                // The children landed in the canonical metadata table and
                // leave it to the show when they are refreshed again.
                val seasonRow = metadataDao.findByRemoteId(seasonRemote.canonical)
                seasonRow.shouldNotBeNull()
                seasonRow.nextRefreshAt.shouldBeNull()
                val episodeRow = metadataDao.findByRemoteId(episodeRemote.canonical)
                episodeRow.shouldNotBeNull()
                episodeRow.nextRefreshAt.shouldBeNull()
                metadataDao.findByRemoteId(showRemote.canonical)?.nextRefreshAt.shouldNotBeNull()
            }

        test("initial import: refresh job for a metadata id with no row creates the row")
            .config(timeout = Duration.parse("10s")) {
                val remoteId = RemoteId.parseOrThrow("wire:movie:555")

                // Sanity: row does not exist yet.
                metadataDao.findByRemoteId(remoteId.canonical) shouldBe null

                val now = Clock.System.now()
                val record = ProviderRecord.Movie(
                    remoteId = remoteId,
                    title = "First-Time Import",
                    releaseDate = now - 30.days,
                    tmdbId = 555,
                )

                val cadence = RefreshCadence(FakeSettings())
                val writer = MetadataWriter(db, cadence)
                val provider = StubProvider(record = record)
                val core = CoreMetadataService(ProviderChain(setOf(provider)), writer)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val refresher = MetadataRefresher(
                    coreMetadataService = core,
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                // The IDENTIFY worker queues this job with the RemoteId form as
                // the target id (the row has no opaque id yet).
                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = remoteId.canonical,
                        targetPath = "/metadata/${remoteId.canonical}",
                        payload = JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.REFRESH_METADATA, "test")!!
                refresher.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                val created = metadataDao.findByRemoteId(remoteId.canonical).shouldNotBeNull()
                created.title shouldBe "First-Time Import"
                created.metadataRevision shouldBe 1
                // `id` is the writer-allocated opaque id, not the RemoteId form.
                created.id.value.contains(':') shouldBe false
            }

        test("refresh job is idempotent: re-running the same job converges and bumps revision")
            .config(timeout = Duration.parse("10s")) {
                val remoteId = RemoteId.parseOrThrow("wire:movie:111")
                val now = Clock.System.now()
                val record = ProviderRecord.Movie(
                    remoteId = remoteId,
                    title = "Idempotent",
                    releaseDate = now - 30.days,
                    tmdbId = 111,
                )

                val cadence = RefreshCadence(FakeSettings())
                val writer = MetadataWriter(db, cadence)
                val provider = StubProvider(record = record)
                val core = CoreMetadataService(ProviderChain(setOf(provider)), writer)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val refresher = MetadataRefresher(
                    coreMetadataService = core,
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                // First pass: initial import.
                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = remoteId.canonical,
                        targetPath = "/metadata/${remoteId.canonical}",
                        payload = JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                refresher
                    .run(queue.claimNext(Stage.REFRESH_METADATA, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                val firstRow = metadataDao.findByRemoteId(remoteId.canonical).shouldNotBeNull()
                firstRow.metadataRevision shouldBe 1

                // Second pass: a fresh job for the same target. Mid-import-crash
                // recovery looks like this — the first attempt already wrote the
                // row; a retry must succeed via SQL upsert and bump the revision.
                // The retry submits with the row's actual id (the writer
                // allocated an opaque id on the first pass).
                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = firstRow.id.value,
                        targetPath = "/metadata/${firstRow.id.value}",
                        payload = JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                refresher
                    .run(queue.claimNext(Stage.REFRESH_METADATA, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                metadataDao.find(firstRow.id)!!.metadataRevision shouldBe 2
            }

        test("crash during REFRESH_METADATA + recovery: every image still ends up enqueued for fetch")
            .config(timeout = Duration.parse("10s")) {
                // User's scenario: server killed mid-import. Refresh job that was
                // RUNNING at shutdown stays stuck — no recovery would mean the
                // images it was about to enqueue are lost. With recoverStaleClaims
                // the job is reset to PENDING; on the next claim the refresher
                // re-runs (idempotent thanks to MetadataWriter's SQL upsert) and
                // re-enqueues every PendingImageDownload.
                val showRemote = RemoteId.parseOrThrow("wire:tv:42")
                val seasonRemote = RemoteId.parseOrThrow("wire:tv:42-1")
                val episodeRemote = RemoteId.parseOrThrow("wire:tv:42-1-1")

                val now = Clock.System.now()
                val poster = ProviderImageSource(remoteUrl = "https://x/poster.jpg", imageType = ImageType.POSTER)
                val backdrop = ProviderImageSource(remoteUrl = "https://x/backdrop.jpg", imageType = ImageType.BACKDROP)
                val seasonPoster = ProviderImageSource(remoteUrl = "https://x/s1.jpg", imageType = ImageType.POSTER)
                val episodeStill = ProviderImageSource(remoteUrl = "https://x/s1e1.jpg", imageType = ImageType.POSTER)

                val record = ProviderRecord.TvShow(
                    remoteId = showRemote,
                    title = "Show",
                    firstAirDate = now - 365.days,
                    images = listOf(poster, backdrop),
                    seasons = listOf(
                        ProviderRecord.TvSeason(
                            remoteId = seasonRemote,
                            showRemoteId = showRemote,
                            seasonNumber = 1,
                            images = listOf(seasonPoster),
                            episodes = listOf(
                                ProviderRecord.TvEpisode(
                                    remoteId = episodeRemote,
                                    showRemoteId = showRemote,
                                    seasonNumber = 1,
                                    episodeNumber = 1,
                                    title = "Pilot",
                                    images = listOf(episodeStill),
                                ),
                            ),
                        ),
                    ),
                )

                val cadence = RefreshCadence(FakeSettings())
                val writer = MetadataWriter(db, cadence)
                val provider = StubProvider(record = record)
                val core = CoreMetadataService(ProviderChain(setOf(provider)), writer)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val refresher = MetadataRefresher(
                    coreMetadataService = core,
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = showRemote.canonical,
                        targetPath = "/metadata/${showRemote.canonical}",
                        payload = JobPayload.RefreshMetadata(RefreshDepth.SELF_AND_DESCENDANTS).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                // Simulate the worker getting through claim() but being killed
                // before it could call run(): the row is RUNNING, no follow-up
                // FETCH_IMAGE jobs were enqueued.
                val abandoned = queue.claimNext(Stage.REFRESH_METADATA, "pre-crash")!!
                jobDao.runningJobs().filter { it.stage == Stage.REFRESH_METADATA } shouldHaveSize 1
                // Confirm no FETCH_IMAGE work has been enqueued yet.
                queue.claimNext(Stage.FETCH_IMAGE, "post-restart") shouldBe null

                // Restart sweep.
                jobDao.recoverStaleClaims(now = System.currentTimeMillis()) shouldBe 1
                jobDao.runningJobs().filter { it.stage == Stage.REFRESH_METADATA } shouldHaveSize 0

                // Resume: claim the recovered row and run the refresher. Same
                // record, same writer: SQL upsert keeps it idempotent. The
                // recovered claim should match the original job id.
                val resumed = queue.claimNext(Stage.REFRESH_METADATA, "post-restart")
                resumed.shouldNotBeNull()
                resumed.row.id shouldBe abandoned.row.id
                refresher.run(resumed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                // Every image source from the record now has a FETCH_IMAGE row.
                // This is the bug the test pins: without recovery, these rows
                // would never have been written.
                val expectedUrls = setOf(
                    poster.remoteUrl,
                    backdrop.remoteUrl,
                    seasonPoster.remoteUrl,
                    episodeStill.remoteUrl,
                )
                val seenUrls = mutableSetOf<String>()
                while (true) {
                    val img = queue.claimNext(Stage.FETCH_IMAGE, "drain") ?: break
                    val payload = img.row.payload.orEmpty()
                    expectedUrls.firstOrNull { payload.contains(it) }?.let { seenUrls += it }
                }
                seenUrls shouldBe expectedUrls

                // And metadata for the show + season + episode is in place,
                // looked up by RemoteId since the writer assigns opaque ids.
                metadataDao.findByRemoteId(showRemote.canonical).shouldNotBeNull()
                metadataDao.findByRemoteId(seasonRemote.canonical).shouldNotBeNull()
                metadataDao.findByRemoteId(episodeRemote.canonical).shouldNotBeNull()
            }

        test("REFRESH_METADATA with a non-RemoteId target id fails with ProviderFailure")
            .config(timeout = Duration.parse("10s")) {
                // Garbage-in case: a job with a target_id that is neither a known
                // metadata row nor a parseable RemoteId. The refresher cannot
                // derive a provider and rejects the claim cleanly rather than
                // crashing the worker loop.
                val cadence = RefreshCadence(FakeSettings())
                val writer = MetadataWriter(db, cadence)
                val provider = StubProvider(
                    record = ProviderRecord.Movie(
                        remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                        title = "_",
                    ),
                )
                val core = CoreMetadataService(ProviderChain(setOf(provider)), writer)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val refresher = MetadataRefresher(
                    coreMetadataService = core,
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                queue.submit(
                    testNewJobRow(
                        stage = Stage.REFRESH_METADATA,
                        targetKind = TargetKind.METADATA,
                        targetId = "not-a-remote-id",
                        targetPath = "/metadata/not-a-remote-id",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.REFRESH_METADATA, "test")!!
                refresher
                    .run(claimed)
                    .shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
            }

        /** Refreshes a movie with a ready file by calling [fetch], during which the file has to stay as it is. */
        suspend fun refreshMovie(fetch: () -> WorkerOutcome<ProviderRecord>): Pair<LifecycleState?, WorkerOutcome<*>> {
            val remoteId = RemoteId.parseOrThrow("wire:movie:1")
            val titles = TestLibrary(db)
            val movie = titles.addMovie("movie", hasFile = false)
            db.execute("UPDATE metadata SET remote_id = ? WHERE id = ?", remoteId.canonical, movie.value)
            val file = titles.addFile(movie)
            mediaLinkDao.setLifecycleState(file, LifecycleState.READY)
            val provider = object : MetadataProvider by StubProvider(record = ProviderRecord.Movie(remoteId = remoteId, title = "Movie")) {
                override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> {
                    mediaLinkDao.getLifecycleState(file) shouldBe LifecycleState.READY
                    return fetch()
                }
            }
            val queue = SqliteJobQueue(SqliteJobDao(db))
            val refresher = MetadataRefresher(
                coreMetadataService = CoreMetadataService(
                    ProviderChain(setOf(provider)),
                    MetadataWriter(db, RefreshCadence(FakeSettings())),
                ),
                imageStore = imageStore,
                metadataDao = metadataDao,
                mediaLinkDao = mediaLinkDao,
                queue = queue,
                lifecycle = LifecyclePublisher(),
                nfoExporter = mockk(relaxed = true),
                bookDetails = mockk(relaxed = true),
                musicDetails = mockk(relaxed = true),
                logos = mockk(relaxed = true),
            )
            queue.submit(testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, movie.value, "/metadata/movie", nextAttemptAt = 0))
            val outcome = refresher.run(queue.claimNext(Stage.REFRESH_METADATA, "test")!!)
            return mediaLinkDao.getLifecycleState(file) to outcome
        }

        val movieRecord = ProviderRecord.Movie(remoteId = RemoteId.parseOrThrow("wire:movie:1"), title = "Movie")

        test("a file can be played while and after its title is refreshed") {
            val (state, outcome) = refreshMovie { WorkerOutcome.Success(movieRecord) }
            state shouldBe LifecycleState.READY
            outcome.shouldBeInstanceOf<WorkerOutcome.Success<*>>()
        }

        test("a file can still be played when its title can't be refreshed") {
            val (state, outcome) = refreshMovie { error("unexpected") }
            state shouldBe LifecycleState.READY
            outcome.shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
        }

        test("a new cast is told once for the whole show and written to its file") {
            val library = TestLibrary(db)
            val show = library.addShow("show", mapOf(1 to 3))
            mediaLinkDao.findByRootMetadataIds(listOf(show), ContentAccess.All).forEach {
                mediaLinkDao.setLifecycleState(it.id, LifecycleState.READY)
            }
            val publisher = LifecyclePublisher()
            val exporter = mockk<NfoExporter>(relaxed = true)
            val refresher = MetadataRefresher(
                coreMetadataService = mockk(),
                imageStore = imageStore,
                metadataDao = metadataDao,
                mediaLinkDao = mediaLinkDao,
                queue = mockk(),
                lifecycle = publisher,
                nfoExporter = exporter,
                bookDetails = mockk(),
                musicDetails = mockk(),
                logos = mockk(),
            )
            val events = mutableListOf<LifecycleEvent>()
            val job = launch(start = CoroutineStart.UNDISPATCHED) { publisher.events.collect { events += it } }
            refresher.publishCast(show)
            // Its title is gone.
            refresher.publishCast(MetadataId("gone"))
            yield()
            job.cancelAndJoin()
            events.single().shouldBeInstanceOf<LifecycleEvent.Refreshed>()
            coVerify(exactly = 1) { exporter.writeEdited(match { it.id == show }) }
        }

        test("a refresh that is cancelled is no failure") {
            shouldThrow<CancellationException> { refreshMovie { throw CancellationException() } }
        }

        test("a refresh with new episodes identifies the files that were missing one")
            .config(timeout = Duration.parse("10s")) {
                val showRemote = RemoteId.parseOrThrow("wire:tv:99")

                fun season(number: Int) =
                    ProviderRecord.TvSeason(
                        remoteId = RemoteId.parseOrThrow("wire:tv:99-$number"),
                        showRemoteId = showRemote,
                        seasonNumber = number,
                        episodes = listOf(
                            ProviderRecord.TvEpisode(
                                remoteId = RemoteId.parseOrThrow("wire:tv:99-$number-1"),
                                showRemoteId = showRemote,
                                seasonNumber = number,
                                episodeNumber = 1,
                                title = "Episode",
                            ),
                        ),
                    )
                val record = ProviderRecord.TvShow(remoteId = showRemote, title = "Show", seasons = listOf(season(1)))
                val writer = MetadataWriter(db, RefreshCadence(FakeSettings()))
                val show = writer
                    .write(record, ProviderId("wire"))
                    .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                    .value
                    .shouldBeInstanceOf<MetadataMutation.TvShow>()

                val libraryDao = LibraryDao(db)
                libraryDao.insertDefaultLibraries()
                val libraryId = libraryDao.all().first { it.mediaKind == MediaKind.TV }.id
                val showFolder = libraryDao.insertDirectory(null, libraryId, "/tv/Show")
                val otherFolder = libraryDao.insertDirectory(null, libraryId, "/tv/Other")
                val specialsFolder = libraryDao.insertDirectory(null, libraryId, "/tv/Show Specials")
                val now = Clock.System.now()

                suspend fun addFile(
                    id: String,
                    parent: Directory,
                    metadataId: MetadataId? = null,
                    problem: String? = null,
                ) {
                    val folder = libraryDao.insertDirectory(parent.id, libraryId, "${parent.filePath}/$id")
                    mediaLinkDao.insertLink(
                        MediaLink(
                            id = MediaLinkId(id),
                            directoryId = folder.id,
                            filePath = "${folder.filePath}/file.mkv",
                            descriptor = Descriptor.VIDEO,
                            mediaKind = MediaKind.TV,
                            type = MediaLinkType.LOCAL,
                            createdAt = now,
                            updatedAt = now,
                            metadataId = metadataId,
                            rootMetadataId = metadataId?.let { show.metadataId },
                        ),
                    )
                    if (metadataId != null) return
                    db
                        .insertInto(MEDIA_LINK_PROBLEM)
                        .set(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID, MediaLinkId(id))
                        .set(MEDIA_LINK_PROBLEM.STAGE, Stage.IDENTIFY.name)
                        .set(MEDIA_LINK_PROBLEM.CODE, ProblemCode.NEEDS_EPISODE.name)
                        .set(MEDIA_LINK_PROBLEM.MESSAGE, problem)
                        .set(MEDIA_LINK_PROBLEM.FIRST_AT, 1L)
                        .set(MEDIA_LINK_PROBLEM.LAST_AT, 1L)
                        .set(MEDIA_LINK_PROBLEM.CAUSE, "SYSTEM")
                        .execute()
                }
                addFile("linked", showFolder, show.episodeIds.single())
                addFile("special", showFolder)
                addFile("unrelated", otherFolder, problem = "S0E1 not present in wire:tv:199 metadata")
                addFile("only-specials", specialsFolder, problem = "S0E1 not present in wire:tv:99 metadata")

                val queue = SqliteJobQueue(SqliteJobDao(db))
                val provider = StubProvider(record = record.copy(seasons = listOf(season(0), season(1))))
                val refresher = MetadataRefresher(
                    coreMetadataService = CoreMetadataService(ProviderChain(setOf(provider)), writer),
                    imageStore = imageStore,
                    metadataDao = metadataDao,
                    mediaLinkDao = mediaLinkDao,
                    queue = queue,
                    lifecycle = LifecyclePublisher(),
                    nfoExporter = mockk(relaxed = true),
                    bookDetails = mockk(relaxed = true),
                    musicDetails = mockk(relaxed = true),
                    logos = mockk(relaxed = true),
                )

                suspend fun refresh() {
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.REFRESH_METADATA,
                            targetKind = TargetKind.METADATA,
                            targetId = show.metadataId.value,
                            targetPath = "/metadata/${show.metadataId.value}",
                            nextAttemptAt = 0,
                        ),
                    )
                    refresher
                        .run(queue.claimNext(Stage.REFRESH_METADATA, "test")!!)
                        .shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                }
                refresh()
                val identified = List(2) {
                    queue
                        .claimNext(Stage.IDENTIFY, "test")
                        .shouldNotBeNull()
                        .row.targetId
                }
                identified shouldContainExactlyInAnyOrder listOf("special", "only-specials")
                queue.claimNext(Stage.IDENTIFY, "test").shouldBeNull()

                // Nothing new, so the files that are still unknown are left alone.
                refresh()
                queue.claimNext(Stage.IDENTIFY, "test").shouldBeNull()
            }
    })
