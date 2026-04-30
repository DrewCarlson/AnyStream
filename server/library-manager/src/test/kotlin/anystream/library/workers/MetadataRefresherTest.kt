package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.metadata.core.CoreMetadataService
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
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.future.await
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
    override suspend fun imagesRefetchActiveCadence() = 7.days
    override suspend fun imagesRefetchIdleCadence() = 90.days
}

private class StubProvider(
    override val id: ProviderId = ProviderId("wire"),
    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE, MediaKind.TV),
    private val record: ProviderRecord,
) : MetadataProvider {
    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        WorkerOutcome.Success(emptyList())

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        WorkerOutcome.Success(record)

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> =
        WorkerOutcome.Failure.IoFailure()
}

class MetadataRefresherTest : FunSpec({

    val db by bindTestDatabase()
    val metadataDao by bindForTest({ MetadataDao(db) })
    val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
    @Suppress("UNUSED_VARIABLE")
    val libraryDao by bindForTest({ LibraryDao(db) })

    test("refresh on a movie metadata bumps revision and enqueues FETCH_IMAGE per image")
        .config(timeout = Duration.parse("10s")) {
            val remoteId = RemoteId.parseOrThrow("wire:MOVIE:42")
            val metadataId = MetadataId(remoteId.canonical)

            val now = Clock.System.now()
            metadataDao.insertMetadata(
                Metadata(
                    id = metadataId,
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
            val core = CoreMetadataService(ProviderChain(listOf(provider)), writer)

            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)

            val refresher = MetadataRefresher(
                coreMetadataService = core,
                metadataDao = metadataDao,
                mediaLinkDao = mediaLinkDao,
                refreshCadence = cadence,
                queue = queue,
                lifecycle = LifecyclePublisher(),
                db = db,
            )

            queue.submit(
                NewJobRow(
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

    test("SELF_AND_DESCENDANTS on a show fans out per-season and per-episode REFRESH_METADATA jobs")
        .config(timeout = Duration.parse("10s")) {
            val showRemote = RemoteId.parseOrThrow("wire:TV:99")
            val seasonRemote = RemoteId.parseOrThrow("wire:TV:99-1")
            val episodeRemote = RemoteId.parseOrThrow("wire:TV:99-1-1")
            val showId = MetadataId(showRemote.canonical)

            val now = Clock.System.now()
            metadataDao.insertMetadata(
                Metadata(
                    id = showId,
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
            val core = CoreMetadataService(ProviderChain(listOf(provider)), writer)
            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val refresher = MetadataRefresher(
                coreMetadataService = core,
                metadataDao = metadataDao,
                mediaLinkDao = mediaLinkDao,
                refreshCadence = cadence,
                queue = queue,
                lifecycle = LifecyclePublisher(),
                db = db,
            )

            queue.submit(
                NewJobRow(
                    stage = Stage.REFRESH_METADATA,
                    targetKind = TargetKind.METADATA,
                    targetId = showId.value,
                    targetPath = "/metadata/${showId.value}",
                    payload = "{\"depth\":\"${RefreshDepth.SELF_AND_DESCENDANTS.name}\"}",
                    nextAttemptAt = 0,
                ),
            )
            val claimed = queue.claimNext(Stage.REFRESH_METADATA, "test")!!
            refresher.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

            val followups = mutableListOf<String>()
            while (true) {
                val next = queue.claimNext(Stage.REFRESH_METADATA, "test") ?: break
                followups += next.row.targetId
            }
            // One season + one episode = 2 follow-ups.
            followups shouldHaveSize 2
            followups.contains(seasonRemote.canonical) shouldBe true
            followups.contains(episodeRemote.canonical) shouldBe true
        }
})
