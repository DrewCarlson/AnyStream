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
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.library.CommandCoordinator
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobResult
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.Descriptor
import anystream.models.ItemChangeKind
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Clock
import kotlin.time.Duration

private class SearchOnlyProvider(
    private val matches: List<ProviderMatch>,
    private val onSearchInvoked: (() -> Unit)? = null,
    private val searchFailure: WorkerOutcome.Failure? = null,
) : MetadataProvider {
    override val id: ProviderId = ProviderId("wire")
    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE, MediaKind.TV)

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        onSearchInvoked?.invoke()
        searchFailure?.let { return it }
        return WorkerOutcome.Success(matches.filter { it.mediaKind == query.mediaKind })
    }

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        WorkerOutcome.Failure.ProviderFailure(providerId = "wire")

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = WorkerOutcome.Failure.IoFailure()
}

class IdentifierTest :
    FunSpec({

        val testTimeout = Duration.parse("10s")
        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val fs by bindFileSystem()

        suspend fun seedScannedMovie(): Pair<anystream.models.MediaLink, java.nio.file.Path> {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val moviesRoot = fs.getPath("/movies").createDirectory()
            val movieDir = moviesRoot.resolve("My Movie (2020)").createDirectory()
            val moviePath = movieDir.resolve("My Movie (2020).mp4").createFile()
            libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
            val parentDir = libraryDao.insertDirectory(
                parentId = libraryDao.fetchDirectoryByPath(moviesRoot.absolutePathString())!!.id,
                libraryId = library.id,
                path = movieDir.absolutePathString(),
            )
            val link = moviePath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, parentDir.id)
            mediaLinkDao.insertLink(link).shouldBeTrue()
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
            return link to moviePath
        }

        fun makeIdentifier(provider: SearchOnlyProvider): Triple<Identifier, SqliteJobDao, SqliteJobQueue> {
            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val resolver = PolicyResolver(jobDao, SqliteCommandPolicyDao(db))
            val coordinator = CommandCoordinator(jobDao, resolver, stubJobScopeResolver())
            val core = CoreMetadataService(ProviderChain(setOf(provider)), MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
            val identifier = Identifier(
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                metadataDao = metadataDao,
                queue = queue,
                coordinator = coordinator,
                core = core,
                fs = fs,
                lifecycle = LifecyclePublisher(),
            )
            return Triple(identifier, jobDao, queue)
        }

        test("movie metadata already in DB: link directly and queue ANALYZE")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val remoteId = RemoteId.parseOrThrow("wire:movie:42")
                val now = Clock.System.now()
                val seededMovieId = MetadataId(ObjectId.next())
                metadataDao.insertMetadata(
                    Metadata(
                        id = seededMovieId,
                        remoteId = remoteId.canonical,
                        title = "My Movie",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val provider = SearchOnlyProvider(
                    matches = listOf(
                        ProviderMatch(
                            providerId = ProviderId("wire"),
                            remoteId = remoteId,
                            mediaKind = MediaKind.MOVIE,
                            title = "My Movie",
                            year = 2020,
                        ),
                    ),
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                val outcome = identifier.run(claimed)
                outcome.shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)
            }

        test("movie metadata missing: enqueues REFRESH_METADATA and re-enqueues IDENTIFY with parent")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val remoteId = RemoteId.parseOrThrow("wire:movie:99")
                val provider = SearchOnlyProvider(
                    matches = listOf(
                        ProviderMatch(
                            providerId = ProviderId("wire"),
                            remoteId = remoteId,
                            mediaKind = MediaKind.MOVIE,
                            title = "My Movie",
                            year = 2020,
                        ),
                    ),
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                // First-pass identify is done; one REFRESH_METADATA queued for the
                // movie, plus a second IDENTIFY held behind it via parent_job_id.
                val refreshJobs = jobDao
                    .listByTarget(TargetKind.METADATA.name, MetadataId(remoteId.canonical).value)
                    .filter { it.stage == Stage.REFRESH_METADATA }
                refreshJobs.shouldHaveSize(1)

                val identifyJobs = jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.IDENTIFY }
                // Two: the original (now DONE) + the re-enqueued (PENDING under parent).
                identifyJobs shouldHaveSize 2
                val held = identifyJobs.first { it.parentJobId != null }
                held.parentJobId shouldBe refreshJobs.single().id
                held.payload.shouldBeInstanceOf<String>()
            }

        test("resume after refresh: payload-driven link of pre-existing metadata")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val remoteId = RemoteId.parseOrThrow("wire:movie:7")
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = MetadataId(ObjectId.next()),
                        remoteId = remoteId.canonical,
                        title = "My Movie",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val provider = SearchOnlyProvider(matches = emptyList())
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        payload = JobPayload.Identify(rootRemoteId = remoteId).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)
            }

        test("manual match uses the selected metadata without provider search")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val remoteId = RemoteId.parseOrThrow("wire:movie:7")
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = MetadataId(ObjectId.next()),
                        remoteId = remoteId.canonical,
                        title = "My Movie",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val provider = SearchOnlyProvider(matches = emptyList())
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        payload = JobPayload.ManualMatch(remoteId).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)
            }

        // ---- TV episode flows --------------------------------------------------

        suspend fun seedScannedEpisode(): Triple<anystream.models.MediaLink, java.nio.file.Path, anystream.models.DirectoryId> {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
            val tvRoot = fs.getPath("/tv").createDirectory()
            val showDir = tvRoot.resolve("My Show (2020)").createDirectory()
            val seasonDir = showDir.resolve("Season 1").createDirectory()
            val episodePath = seasonDir.resolve("My Show - S01E03 - Pilot.mkv").createFile()
            libraryDao.insertDirectory(null, library.id, tvRoot.absolutePathString())
            val rootDirRow = libraryDao.fetchDirectoryByPath(tvRoot.absolutePathString())!!
            val showDirRow = libraryDao.insertDirectory(rootDirRow.id, library.id, showDir.absolutePathString())
            val seasonDirRow = libraryDao.insertDirectory(showDirRow.id, library.id, seasonDir.absolutePathString())
            val link = episodePath.toMediaLink(MediaKind.TV, Descriptor.VIDEO, seasonDirRow.id)
            mediaLinkDao.insertLink(link).shouldBeTrue()
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
            return Triple(link, episodePath, showDirRow.id)
        }

        /** Result of [seedShowAndEpisode] — opaque ids of the seeded rows. */
        data class SeededShow(
            val showId: MetadataId,
            val episodeId: MetadataId,
        )

        suspend fun seedShowAndEpisode(
            showRemoteId: RemoteId,
            season: Int,
            episode: Int,
        ): SeededShow {
            val now = Clock.System.now()
            val showId = MetadataId(ObjectId.next())
            val episodeId = MetadataId(ObjectId.next())
            val episodeRemote = "${showRemoteId.canonical}-$season-$episode"
            metadataDao.insertMetadata(
                Metadata(
                    id = showId,
                    remoteId = showRemoteId.canonical,
                    title = "My Show",
                    mediaKind = MediaKind.TV,
                    mediaType = MediaType.TV_SHOW,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            metadataDao.insertMetadata(
                Metadata(
                    id = episodeId,
                    remoteId = episodeRemote,
                    rootId = showId,
                    title = "Pilot",
                    mediaKind = MediaKind.TV,
                    mediaType = MediaType.TV_EPISODE,
                    index = episode,
                    parentIndex = season,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            return SeededShow(showId, episodeId)
        }

        test("TV episode: a sibling under the same show directory is already linked → skip provider search entirely")
            .config(timeout = testTimeout) {
                // Performance regression: provider search is the most
                // expensive step (network round-trip per call). Once any
                // sibling episode under a show directory is matched, we know
                // the show metadata id locally — every subsequent episode
                // must resolve through that without re-asking the provider.
                // Asserted by handing the worker a provider whose `search`
                // throws if invoked.
                val (link, _, seasonDirId) = seedScannedEpisode()
                val showRemote = RemoteId.parseOrThrow("wire:tv:1234")
                val seeded = seedShowAndEpisode(showRemote, season = 1, episode = 3)

                // Seed a sibling episode file in the same season directory
                // and link it to the show — this is what gives the worker a
                // local-only path to the show id.
                val siblingPath = fs
                    .getPath("/tv/My Show (2020)/Season 1/My Show - S01E04 - Sibling.mkv")
                    .createFile()
                val sibling = siblingPath.toMediaLink(MediaKind.TV, Descriptor.VIDEO, seasonDirId)
                mediaLinkDao.insertLink(sibling).shouldBeTrue()
                mediaLinkDao.updateMetadataIds(
                    MediaLinkMetadataUpdate(
                        mediaLinkId = sibling.id,
                        metadataId = seeded.episodeId,
                        rootMetadataId = seeded.showId,
                    ),
                )

                val explodingProvider = SearchOnlyProvider(
                    matches = emptyList(),
                    onSearchInvoked = { error("provider.search must not be called when a sibling already knows the show") },
                )
                val (identifier, jobDao, queue) = makeIdentifier(explodingProvider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                val refreshed = mediaLinkDao.findById(link.id)!!
                refreshed.metadataId shouldBe seeded.episodeId
                refreshed.rootMetadataId shouldBe seeded.showId
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)
            }

        test("TV episode happy path: show + episode in DB → links episode and queues ANALYZE")
            .config(timeout = testTimeout) {
                val (link, _, _) = seedScannedEpisode()
                val showRemote = RemoteId.parseOrThrow("wire:tv:1234")
                val seeded = seedShowAndEpisode(showRemote, season = 1, episode = 3)

                val provider = SearchOnlyProvider(
                    matches = listOf(
                        ProviderMatch(
                            providerId = ProviderId("wire"),
                            remoteId = showRemote,
                            mediaKind = MediaKind.TV,
                            title = "My Show",
                            year = 2020,
                        ),
                    ),
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
                // Episode metadata link points at the episode row; root points at show.
                val refreshed = mediaLinkDao.findById(link.id)!!
                refreshed.metadataId shouldBe seeded.episodeId
                refreshed.rootMetadataId shouldBe seeded.showId

                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)
            }

        test("TV episode: show in DB but episode S/E not present → fails the link without re-refreshing the show")
            .config(timeout = testTimeout) {
                // Provider tree is authoritative: if (season, episode) isn't
                // there after the show is imported, refreshing again won't
                // produce it. Fail the link rather than re-running the import.
                val (link, _, _) = seedScannedEpisode()
                val showRemote = RemoteId.parseOrThrow("wire:tv:5555")
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = MetadataId(ObjectId.next()),
                        remoteId = showRemote.canonical,
                        title = "My Show",
                        mediaKind = MediaKind.TV,
                        mediaType = MediaType.TV_SHOW,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )

                val provider = SearchOnlyProvider(
                    matches = listOf(
                        ProviderMatch(
                            providerId = ProviderId("wire"),
                            remoteId = showRemote,
                            mediaKind = MediaKind.TV,
                            title = "My Show",
                            year = 2020,
                        ),
                    ),
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Failure.Problem>()
                    .code shouldBe ProblemCode.NEEDS_EPISODE

                jobDao
                    .listByTarget(TargetKind.METADATA.name, MetadataId(showRemote.canonical).value)
                    .filter { it.stage == Stage.REFRESH_METADATA }
                    .shouldHaveSize(0)
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.IDENTIFY && it.parentJobId != null }
                    .shouldHaveSize(0)
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.FAILED
            }

        test("TV episode resume: refresh produced the show + episode → links episode")
            .config(timeout = testTimeout) {
                val (link, _, _) = seedScannedEpisode()
                val showRemote = RemoteId.parseOrThrow("wire:tv:7777")
                val seeded = seedShowAndEpisode(showRemote, season = 1, episode = 3)

                val (identifier, jobDao, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        payload = JobPayload
                            .Identify(
                                rootRemoteId = showRemote,
                                seasonNumber = 1,
                                episodeNumber = 3,
                            ).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.findById(link.id)!!.metadataId shouldBe seeded.episodeId
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)
            }

        test("TV episode resume: show present but episode S/E missing under it → fails")
            .config(timeout = testTimeout) {
                val (link, _, _) = seedScannedEpisode()
                val showRemote = RemoteId.parseOrThrow("wire:tv:8888")
                // Insert only the show; the resume payload will look for S1E3.
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = MetadataId(ObjectId.next()),
                        remoteId = showRemote.canonical,
                        title = "My Show",
                        mediaKind = MediaKind.TV,
                        mediaType = MediaType.TV_SHOW,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )

                val (identifier, _, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        payload = JobPayload
                            .Identify(
                                rootRemoteId = showRemote,
                                seasonNumber = 1,
                                episodeNumber = 3,
                            ).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Failure.Problem>()
                    .code shouldBe ProblemCode.NEEDS_EPISODE

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.FAILED
            }

        test("resume payload but root metadata still missing after refresh → fails MATCHED-bound link")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val remoteId = RemoteId.parseOrThrow("wire:movie:404")
                // Deliberately do NOT seed metadata — simulates a refresh that
                // failed (e.g. provider returned no record) leaving the resume
                // job to find nothing.
                val (identifier, _, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        payload = JobPayload.Identify(rootRemoteId = remoteId).encode(),
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Failure.Problem>()
                    .code shouldBe ProblemCode.INTERNAL

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.FAILED
            }

        test("search returns no matches → leaves the file unmatched")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val (identifier, _, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                    .value.problem
                    ?.code shouldBe ProblemCode.NO_MATCH
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.SCANNED
            }

        suspend fun identifyAgainst(
            title: String,
            year: Int,
        ): JobResult {
            val (link, _) = seedScannedMovie()
            val remoteId = RemoteId.parseOrThrow("wire:movie:42")
            val now = Clock.System.now()
            metadataDao.insertMetadata(
                Metadata(
                    id = MetadataId(ObjectId.next()),
                    remoteId = remoteId.canonical,
                    title = title,
                    mediaKind = MediaKind.MOVIE,
                    mediaType = MediaType.MOVIE,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            val provider = SearchOnlyProvider(listOf(ProviderMatch(ProviderId("wire"), remoteId, MediaKind.MOVIE, title, year)))
            val (identifier, _, queue) = makeIdentifier(provider)
            queue.submit(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/${link.directoryId.value}/${link.id.value}",
                    nextAttemptAt = 0,
                ),
            )
            val result = identifier
                .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                .shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                .value
            mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
            return result
        }

        test("a confident match records the change without a problem")
            .config(timeout = testTimeout) {
                val result = identifyAgainst("My Movie", 2020)
                result.change?.kind shouldBe ItemChangeKind.MATCHED
                result.problem shouldBe null
            }

        test("a match with a different title is linked but flagged as uncertain")
            .config(timeout = testTimeout) {
                val result = identifyAgainst("Something Else Entirely", 2020)
                result.change?.kind shouldBe ItemChangeKind.MATCHED
                result.problem?.code shouldBe ProblemCode.UNCERTAIN_MATCH
            }

        test("a match from a distant year is flagged as uncertain")
            .config(timeout = testTimeout) {
                identifyAgainst("My Movie", 1987).problem?.code shouldBe ProblemCode.UNCERTAIN_MATCH
            }

        test("provider failure remains retryable instead of becoming an unmatched file")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val (identifier, _, queue) = makeIdentifier(
                    SearchOnlyProvider(emptyList(), searchFailure = WorkerOutcome.Failure.ProviderFailure("wire")),
                )
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.SCANNED
            }

        test("full round-trip: first claim enqueues refresh + holds; once parent DONE the held job links")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val remoteId = RemoteId.parseOrThrow("wire:movie:321")
                val provider = SearchOnlyProvider(
                    matches = listOf(
                        ProviderMatch(
                            providerId = ProviderId("wire"),
                            remoteId = remoteId,
                            mediaKind = MediaKind.MOVIE,
                            title = "My Movie",
                            year = 2020,
                        ),
                    ),
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                // First claim. Search hits, metadata missing → enqueue refresh + hold.
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val firstClaim = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(firstClaim).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                jobDao.complete(firstClaim.row.id, now = 1_000L)

                // Held child must NOT be claimable while parent is PENDING/RUNNING.
                queue.claimNext(Stage.IDENTIFY, "test") shouldBe null

                // Simulate REFRESH_METADATA completing: insert the metadata row
                // and mark the refresh job DONE.
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = MetadataId(ObjectId.next()),
                        remoteId = remoteId.canonical,
                        title = "My Movie",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val refreshJobId = jobDao
                    .listByTarget(TargetKind.METADATA.name, MetadataId(remoteId.canonical).value)
                    .first { it.stage == Stage.REFRESH_METADATA }
                    .id
                jobDao.complete(refreshJobId, now = 2_000L)

                // Held IDENTIFY now claimable.
                val resumed = queue.claimNext(Stage.IDENTIFY, "test")
                resumed.shouldNotBeNull()
                identifier.run(resumed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)
            }

        test("two episodes of the same show submitted in sequence coalesce into a single REFRESH_METADATA")
            .config(timeout = testTimeout) {
                // Two distinct media links under the same show, neither show nor
                // episodes seeded. The first IDENTIFY submits a fresh refresh;
                // the second resolves the same RemoteId and the policy resolver
                // coalesces it into the in-flight refresh.
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val tvRoot = fs.getPath("/tv").createDirectory()
                val showDir = tvRoot.resolve("My Show (2020)").createDirectory()
                val seasonDir = showDir.resolve("Season 1").createDirectory()
                val ep1Path = seasonDir.resolve("My Show - S01E01 - Pilot.mkv").createFile()
                val ep2Path = seasonDir.resolve("My Show - S01E02 - Episode 2.mkv").createFile()
                libraryDao.insertDirectory(null, library.id, tvRoot.absolutePathString())
                val rootDirRow = libraryDao.fetchDirectoryByPath(tvRoot.absolutePathString())!!
                val showDirRow = libraryDao.insertDirectory(rootDirRow.id, library.id, showDir.absolutePathString())
                val seasonDirRow = libraryDao.insertDirectory(showDirRow.id, library.id, seasonDir.absolutePathString())
                val ep1 = ep1Path.toMediaLink(MediaKind.TV, Descriptor.VIDEO, seasonDirRow.id)
                val ep2 = ep2Path.toMediaLink(MediaKind.TV, Descriptor.VIDEO, seasonDirRow.id)
                mediaLinkDao.insertLink(ep1)
                mediaLinkDao.insertLink(ep2)
                mediaLinkDao.setLifecycleState(ep1.id, LifecycleState.SCANNED)
                mediaLinkDao.setLifecycleState(ep2.id, LifecycleState.SCANNED)

                val showRemote = RemoteId.parseOrThrow("wire:tv:6000")
                val provider = SearchOnlyProvider(
                    matches = listOf(
                        ProviderMatch(
                            providerId = ProviderId("wire"),
                            remoteId = showRemote,
                            mediaKind = MediaKind.TV,
                            title = "My Show",
                            year = 2020,
                        ),
                    ),
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                listOf(ep1, ep2).forEach { ep ->
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.IDENTIFY,
                            targetKind = TargetKind.MEDIA_LINK,
                            targetId = ep.id.value,
                            targetPath = "/${ep.directoryId.value}/${ep.id.value}",
                            nextAttemptAt = 0,
                        ),
                    )
                }
                // Drain both IDENTIFY jobs sequentially.
                repeat(2) {
                    val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                    identifier.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                }

                // Exactly ONE REFRESH_METADATA job for the show — the second
                // submission was COALESCED into the first by the policy resolver.
                val refreshJobs = jobDao
                    .listByTarget(TargetKind.METADATA.name, MetadataId(showRemote.canonical).value)
                    .filter { it.stage == Stage.REFRESH_METADATA }
                refreshJobs shouldHaveSize 1

                // Both held IDENTIFY rows point at the same parent.
                val parentJobId = refreshJobs.single().id
                val ep1Held = jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, ep1.id.value)
                    .firstOrNull { it.stage == Stage.IDENTIFY && it.parentJobId == parentJobId }
                val ep2Held = jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, ep2.id.value)
                    .firstOrNull { it.stage == Stage.IDENTIFY && it.parentJobId == parentJobId }
                (ep1Held != null) shouldBe true
                (ep2Held != null) shouldBe true
            }

        test("concurrent IDENTIFY claims for episodes of the same un-imported show enqueue ONE refresh, not N")
            .config(timeout = testTimeout) {
                // The IDENTIFY worker pool can resolve several episodes of the
                // same un-imported show in parallel; each one calls
                // `coordinator.submit(RefreshMetadata)`. Submit must serialize
                // so only the first inserts a refresh and the rest coalesce.
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val tvRoot = fs.getPath("/tv").createDirectory()
                val showDir = tvRoot.resolve("My Show (2020)").createDirectory()
                val seasonDir = showDir.resolve("Season 1").createDirectory()
                val episodes = (1..6).map { ep ->
                    seasonDir.resolve("My Show - S01E0$ep - Title.mkv").createFile()
                }
                libraryDao.insertDirectory(null, library.id, tvRoot.absolutePathString())
                val rootDirRow = libraryDao.fetchDirectoryByPath(tvRoot.absolutePathString())!!
                val showDirRow = libraryDao.insertDirectory(rootDirRow.id, library.id, showDir.absolutePathString())
                val seasonDirRow = libraryDao.insertDirectory(showDirRow.id, library.id, seasonDir.absolutePathString())
                val links = episodes.map { path ->
                    path.toMediaLink(MediaKind.TV, Descriptor.VIDEO, seasonDirRow.id).also { link ->
                        mediaLinkDao.insertLink(link).shouldBeTrue()
                        mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
                    }
                }
                val showRemote = RemoteId.parseOrThrow("wire:tv:6001")
                val provider = SearchOnlyProvider(
                    matches = listOf(
                        ProviderMatch(
                            providerId = ProviderId("wire"),
                            remoteId = showRemote,
                            mediaKind = MediaKind.TV,
                            title = "My Show",
                            year = 2020,
                        ),
                    ),
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)
                links.forEach { link ->
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.IDENTIFY,
                            targetKind = TargetKind.MEDIA_LINK,
                            targetId = link.id.value,
                            targetPath = "/${link.directoryId.value}/${link.id.value}",
                            nextAttemptAt = 0,
                        ),
                    )
                }

                // Claim all IDENTIFY rows up front, then run them in parallel
                // so they all hit `coordinator.submit(RefreshMetadata)` at the
                // same time. The submit transaction must serialize them so
                // only the first inserts a refresh.
                val claimed = links.map { queue.claimNext(Stage.IDENTIFY, "test")!! }
                coroutineScope {
                    claimed
                        .map { c -> async(Dispatchers.IO) { identifier.run(c) } }
                        .forEach { it.await() }
                }

                val refreshJobs = jobDao
                    .listByTarget(TargetKind.METADATA.name, MetadataId(showRemote.canonical).value)
                    .filter { it.stage == Stage.REFRESH_METADATA }
                refreshJobs shouldHaveSize 1
            }

        test("idempotent: re-running IDENTIFY for an already-matched READY link is a no-op")
            .config(timeout = testTimeout) {
                // A leftover IDENTIFY for a link that has already moved past
                // MATCHED (e.g. on restart) must short-circuit — no re-search,
                // no re-link, no extra ANALYZE.
                val (link, _) = seedScannedMovie()
                val seededMovieId = MetadataId(ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = seededMovieId,
                        remoteId = "wire:movie:42",
                        title = "My Movie",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                mediaLinkDao.updateMetadataIds(
                    MediaLinkMetadataUpdate(
                        mediaLinkId = link.id,
                        metadataId = seededMovieId,
                        rootMetadataId = seededMovieId,
                    ),
                )
                mediaLinkDao.setLifecycleState(link.id, LifecycleState.READY)

                // A provider that throws if its search is consulted: proves the
                // worker did not call into provider code at all.
                val provider = SearchOnlyProvider(
                    matches = emptyList(),
                    onSearchInvoked = { error("search must not be called for an already-matched link") },
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                // The link stays at READY, no fresh ANALYZE / REFRESH_METADATA
                // jobs are enqueued, and no held IDENTIFY child is queued.
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.READY
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE } shouldHaveSize 0
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.IDENTIFY && it.id != claimed.row.id } shouldHaveSize 0
            }

        test("idempotent: a stale resume IDENTIFY for a matched link does not re-link or re-queue ANALYZE")
            .config(timeout = testTimeout) {
                // Same shape as above but with a payload-carrying IDENTIFY job
                // (the held-then-resumed shape produced after a REFRESH_METADATA
                // completes). On restart the writer's work is already on disk;
                // resuming must observe that and exit cleanly.
                val (link, _) = seedScannedMovie()
                val seededMovieId = MetadataId(ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = seededMovieId,
                        remoteId = "wire:movie:42",
                        title = "My Movie",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                mediaLinkDao.updateMetadataIds(
                    MediaLinkMetadataUpdate(
                        mediaLinkId = link.id,
                        metadataId = seededMovieId,
                        rootMetadataId = seededMovieId,
                    ),
                )
                mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED)

                val provider = SearchOnlyProvider(
                    matches = emptyList(),
                    onSearchInvoked = { error("search must not be called for an already-matched link") },
                )
                val (identifier, jobDao, queue) = makeIdentifier(provider)

                val payload = JobPayload
                    .Identify(rootRemoteId = RemoteId.parseOrThrow("wire:movie:42"))
                    .encode()
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        payload = payload,
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.ANALYZE } shouldHaveSize 0
            }
    })
