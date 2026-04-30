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
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.library.CommandCoordinator
import anystream.library.jobs.JobPayload
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Clock
import kotlin.time.Duration

private class SearchOnlyProvider(
    private val matches: List<ProviderMatch>,
) : MetadataProvider {
    override val id: ProviderId = ProviderId("wire")
    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE, MediaKind.TV)

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        WorkerOutcome.Success(matches.filter { it.mediaKind == query.mediaKind })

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
            val coordinator = CommandCoordinator(jobDao, resolver)
            val core = CoreMetadataService(ProviderChain(setOf(provider)), MetadataWriter(db))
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
                    NewJobRow(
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
                    NewJobRow(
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
                    NewJobRow(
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
                    NewJobRow(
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

        test("TV episode: show in DB but episode missing → enqueues refresh and re-enqueues self")
            .config(timeout = testTimeout) {
                val (link, _, _) = seedScannedEpisode()
                val showRemote = RemoteId.parseOrThrow("wire:tv:5555")
                // Insert the show only — no episode row.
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
                    NewJobRow(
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

                val refreshJobs = jobDao
                    .listByTarget(TargetKind.METADATA.name, MetadataId(showRemote.canonical).value)
                    .filter { it.stage == Stage.REFRESH_METADATA }
                refreshJobs shouldHaveSize 1

                val held = jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                    .filter { it.stage == Stage.IDENTIFY && it.parentJobId != null }
                held shouldHaveSize 1
                held.first().parentJobId shouldBe refreshJobs.single().id
                // Payload encodes show RemoteId + season/episode for the resume pass.
                val payload = held.first().payload!!
                payload.contains(showRemote.canonical) shouldBe true
                payload.contains("\"seasonNumber\":1") shouldBe true
                payload.contains("\"episodeNumber\":3") shouldBe true
            }

        test("TV episode resume: refresh produced the show + episode → links episode")
            .config(timeout = testTimeout) {
                val (link, _, _) = seedScannedEpisode()
                val showRemote = RemoteId.parseOrThrow("wire:tv:7777")
                val seeded = seedShowAndEpisode(showRemote, season = 1, episode = 3)

                val (identifier, jobDao, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))

                queue.submit(
                    NewJobRow(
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
                    NewJobRow(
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
                    .shouldBeInstanceOf<WorkerOutcome.Failure.ParserFailure>()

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
                    NewJobRow(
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
                    .shouldBeInstanceOf<WorkerOutcome.Failure.ParserFailure>()

                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.FAILED
            }

        test("search returns no matches → marks media link FAILED")
            .config(timeout = testTimeout) {
                val (link, _) = seedScannedMovie()
                val (identifier, _, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))
                queue.submit(
                    NewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                identifier
                    .run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                    .shouldBeInstanceOf<WorkerOutcome.Failure.ParserFailure>()
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.FAILED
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
                    NewJobRow(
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
                        NewJobRow(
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
    })
