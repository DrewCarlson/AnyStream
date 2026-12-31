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

import anystream.audiobook.AudiobookFileResult
import anystream.audiobook.AudiobookLibrary
import anystream.books.BookFileResult
import anystream.books.BookLibrary
import anystream.commands.JobId
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.RenamedTitle
import anystream.db.ShowOrderDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.isEpisodeChosen
import anystream.db.isFromFile
import anystream.db.pojos.toMediaLink
import anystream.db.tables.references.KEPT_WATCHED
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.library.CommandCoordinator
import anystream.library.ShowMatcher
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobProblem
import anystream.library.jobs.JobResult
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.media.scanner.MediaFileScanner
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
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.ExtraType
import anystream.models.ItemChangeKind
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.models.api.ProblemGroupResult
import anystream.music.MusicFileResult
import anystream.music.MusicLibrary
import anystream.music.MusicPlace
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.LocalDate
import org.jooq.DSLContext
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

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

        fun makeIdentifier(
            provider: MetadataProvider,
            music: MusicLibrary = mockk(),
            audiobooks: AudiobookLibrary = mockk(),
            books: BookLibrary = mockk(),
        ): Triple<Identifier, SqliteJobDao, SqliteJobQueue> {
            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val resolver = PolicyResolver(jobDao, SqliteCommandPolicyDao(db))
            val coordinator = CommandCoordinator(jobDao, resolver, stubJobScopeResolver())
            val core = CoreMetadataService(ProviderChain(setOf(provider)), MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
            val identifier = Identifier(
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                metadataDao = metadataDao,
                showOrderDao = ShowOrderDao(db),
                queue = queue,
                coordinator = coordinator,
                core = core,
                fs = fs,
                lifecycle = LifecyclePublisher(),
                music = music,
                audiobooks = audiobooks,
                books = books,
                scanner = MediaFileScanner(mediaLinkDao, libraryDao, metadataDao, fs, testMediaChangeNotifier()),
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

        test("music is identified by its tags and not by a provider")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MUSIC }
                val root = fs.getPath("/music").createDirectory()
                val directory = libraryDao.insertDirectory(null, library.id, root.absolutePathString())
                val music = mockk<MusicLibrary>()
                val provider = SearchOnlyProvider(emptyList(), onSearchInvoked = { error("Searched for music") })
                val (identifier, jobDao, queue) = makeIdentifier(provider, music)

                suspend fun identify(
                    name: String,
                    result: MusicFileResult,
                ): Pair<MediaLinkId, WorkerOutcome<JobResult>> {
                    coEvery { music.add(any()) } returns result
                    val link = root.resolve(name).createFile().toMediaLink(MediaKind.MUSIC, Descriptor.AUDIO, directory.id)
                    mediaLinkDao.insertLink(link).shouldBeTrue()
                    mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.IDENTIFY,
                            targetKind = TargetKind.MEDIA_LINK,
                            targetId = link.id.value,
                            targetPath = "/${link.directoryId.value}/${link.id.value}",
                            nextAttemptAt = 0,
                        ),
                    )
                    return link.id to identifier.run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                }

                val place = MusicPlace(MetadataId("track"), MetadataId("album"))
                val (added, outcome) = identify("a.mp3", MusicFileResult.Added(place))
                outcome
                    .shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                    .value.change
                    ?.kind shouldBe ItemChangeKind.MATCHED
                mediaLinkDao.getLifecycleState(added) shouldBe LifecycleState.MATCHED
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, added.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)

                val (broken, failure) = identify("b.mp3", MusicFileResult.Unreadable)
                failure.shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().code shouldBe ProblemCode.PROBE_FAILED
                mediaLinkDao.getLifecycleState(broken) shouldBe LifecycleState.FAILED
            }

        test("audiobooks are identified by their tags and not by a provider")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.AUDIOBOOK }
                val root = fs.getPath("/books").createDirectory()
                val directory = libraryDao.insertDirectory(null, library.id, root.absolutePathString())
                val audiobooks = mockk<AudiobookLibrary> {
                    coEvery { add(any()) } returns AudiobookFileResult.Added(MetadataId("book"))
                }
                val provider = SearchOnlyProvider(emptyList(), onSearchInvoked = { error("Searched for a book") })
                val (identifier, _, queue) = makeIdentifier(provider, audiobooks = audiobooks)
                val link = root.resolve("a.m4b").createFile().toMediaLink(MediaKind.AUDIOBOOK, Descriptor.AUDIO, directory.id)
                mediaLinkDao.insertLink(link).shouldBeTrue()
                mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                identifier.run(queue.claimNext(Stage.IDENTIFY, "test")!!).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
            }

        test("books are matched by what their files say")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.BOOK }
                val root = fs.getPath("/books").createDirectory()
                val directory = libraryDao.insertDirectory(null, library.id, root.absolutePathString())
                val books = mockk<BookLibrary>()
                val provider = SearchOnlyProvider(emptyList(), onSearchInvoked = { error("Searched for a book") })
                val (identifier, jobDao, queue) = makeIdentifier(provider, books = books)

                suspend fun identify(
                    name: String,
                    result: BookFileResult,
                ): Pair<MediaLinkId, WorkerOutcome<JobResult>> {
                    coEvery { books.add(any()) } returns result
                    val link = root.resolve(name).createFile().toMediaLink(MediaKind.BOOK, Descriptor.BOOK, directory.id)
                    mediaLinkDao.insertLink(link).shouldBeTrue()
                    mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.IDENTIFY,
                            targetKind = TargetKind.MEDIA_LINK,
                            targetId = link.id.value,
                            targetPath = "/${link.directoryId.value}/${link.id.value}",
                            nextAttemptAt = 0,
                        ),
                    )
                    return link.id to identifier.run(queue.claimNext(Stage.IDENTIFY, "test")!!)
                }

                val (added, outcome) = identify("a.epub", BookFileResult.Added(MetadataId("book")))
                outcome.shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                mediaLinkDao.getLifecycleState(added) shouldBe LifecycleState.MATCHED
                jobDao
                    .listByTarget(TargetKind.MEDIA_LINK.name, added.value)
                    .filter { it.stage == Stage.ANALYZE }
                    .shouldHaveSize(1)

                val (broken, failure) = identify("b.cbr", BookFileResult.Unreadable("RAR archives are not supported"))
                failure.shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().message shouldBe "RAR archives are not supported"
                mediaLinkDao.getLifecycleState(broken) shouldBe LifecycleState.FAILED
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

        test("TV episode: show in DB but episode S/E not present → gets the title of the file after a single refresh of the show")
            .config(timeout = testTimeout) {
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
                val first = queue.claimNext(Stage.IDENTIFY, "test")!!
                identifier.run(first).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()

                val refresh = queue.claimNext(Stage.REFRESH_METADATA, "test").shouldNotBeNull()
                refresh.row.payload
                    .decodeJobPayload<JobPayload.RefreshMetadata>()
                    ?.isCurrent shouldBe true
                queue.claimNext(Stage.IDENTIFY, "test") shouldBe null
                queue.complete(refresh.row.id)
                val second = queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull()
                second.row.parentJobId shouldBe refresh.row.id
                identifier
                    .run(second)
                    .shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                    .value.problem shouldBe null

                jobDao.runningJobs().map { it.stage }.toSet() shouldBe setOf(Stage.IDENTIFY)
                queue.claimNext(Stage.REFRESH_METADATA, "test") shouldBe null
                mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED
                val episode = metadataDao.find(mediaLinkDao.findById(link.id)!!.metadataId!!)!!
                listOf(episode.title, episode.parentIndex, episode.index, episode.isFromFile) shouldBe listOf("Pilot", 1, 3, true)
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

        test("TV episode resume: show present but episode S/E missing under it and not certain → fails")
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
                                uncertain = true,
                                isReloaded = true,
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
                val (identifier, jobDao, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))
                val refresh = queue.submit(
                    testNewJobRow(Stage.REFRESH_METADATA, TargetKind.METADATA, remoteId.canonical, "/metadata", nextAttemptAt = 0),
                )
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/${link.directoryId.value}/${link.id.value}",
                        payload = JobPayload.Identify(rootRemoteId = remoteId).encode(),
                        parentJobId = refresh,
                        nextAttemptAt = 0,
                    ),
                )
                jobDao.complete(queue.claimNext(Stage.REFRESH_METADATA, "test")!!.row.id, 1)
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

        test("episodes of a show that is still loading wait together after one request")
            .config(timeout = testTimeout) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val season = fs.getPath("/tv/My Show (2020)/Season 1").createDirectories()
                val root = libraryDao.insertDirectory(null, library.id, "/tv")
                val show = libraryDao.insertDirectory(root.id, library.id, season.parent.absolutePathString())
                val directory = libraryDao.insertDirectory(show.id, library.id, season.absolutePathString())
                var searches = 0
                val notReady = WorkerOutcome.Failure.NotReady("wire", System.currentTimeMillis() + 60_000, "loading")
                val (identifier, _, queue) = makeIdentifier(
                    SearchOnlyProvider(emptyList(), onSearchInvoked = { searches++ }, searchFailure = notReady),
                )
                var run: JobId? = null
                val links = (1..5).map { number ->
                    val path = season.resolve("My Show - S01E0$number.mkv").createFile()
                    path.toMediaLink(MediaKind.TV, Descriptor.VIDEO, directory.id).also { link ->
                        mediaLinkDao.insertLink(link)
                        mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
                        val job = queue.submit(
                            testNewJobRow(
                                stage = Stage.IDENTIFY,
                                targetKind = TargetKind.MEDIA_LINK,
                                targetId = link.id.value,
                                targetPath = "/${link.directoryId.value}/${link.id.value}",
                                nextAttemptAt = 0,
                                rootJobId = run,
                            ),
                        )
                        run = run ?: job
                    }
                }
                repeat(links.size) {
                    identifier.run(queue.claimNext(Stage.IDENTIFY, "test")!!) shouldBe notReady
                }
                searches shouldBe 1
                links.forEach { mediaLinkDao.getLifecycleState(it.id) shouldBe LifecycleState.SCANNED }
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

        // ---- show folders ------------------------------------------------------

        suspend fun seedShow(
            title: String,
            remoteId: String,
            episodes: IntRange = 1..3,
            year: Int? = null,
        ): MetadataId {
            val now = Clock.System.now()
            val showId = MetadataId(ObjectId.next())
            metadataDao.insertMetadata(
                Metadata(
                    id = showId,
                    remoteId = remoteId,
                    title = title,
                    firstAvailableAt = year?.let { Instant.parse("$it-06-01T00:00:00Z") },
                    mediaKind = MediaKind.TV,
                    mediaType = MediaType.TV_SHOW,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            episodes.forEach { number ->
                metadataDao.insertMetadata(
                    Metadata(
                        id = MetadataId(ObjectId.next()),
                        remoteId = "$remoteId-1-$number",
                        rootId = showId,
                        mediaKind = MediaKind.TV,
                        mediaType = MediaType.TV_EPISODE,
                        index = number,
                        parentIndex = 1,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
            return showId
        }

        suspend fun addEpisode(
            showId: MetadataId,
            season: Int,
            number: Int,
            airedAt: String? = null,
        ) {
            val now = Clock.System.now()
            metadataDao.insertMetadata(
                Metadata(
                    id = MetadataId(ObjectId.next()),
                    remoteId = "${showId.value}-$season-$number",
                    rootId = showId,
                    mediaKind = MediaKind.TV,
                    mediaType = MediaType.TV_EPISODE,
                    index = number,
                    parentIndex = season,
                    firstAvailableAt = airedAt?.let(Instant::parse),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }

        /** Adds the file and its directories, everything up to [root] has a row already or gets one. */
        suspend fun seedEpisodeFile(
            path: String,
            root: String = "/tv",
        ): MediaLinkId {
            libraryDao.insertDefaultLibraries()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
            val file = fs.getPath(path)
            file.parent.createDirectories()
            file.createFile()

            suspend fun directoryId(directory: Path): DirectoryId =
                libraryDao.fetchDirectoryByPath(directory.toString())?.id
                    ?: libraryDao
                        .insertDirectory(
                            parentId = if (directory.toString() == root) null else directoryId(directory.parent),
                            libraryId = library.id,
                            path = directory.toString(),
                        ).id

            val link = file.toMediaLink(MediaKind.TV, Descriptor.VIDEO, directoryId(file.parent))
            mediaLinkDao.insertLink(link).shouldBeTrue()
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
            return link.id
        }

        suspend fun linkTo(
            id: MediaLinkId,
            showId: MetadataId,
            episode: Int = 1,
        ) {
            val episodeId = metadataDao
                .findAllByRootIdAndParentIndexAndType(showId, 1, MediaType.TV_EPISODE)
                .first { it.index == episode }
                .id
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(id, episodeId, showId))
            mediaLinkDao.setLifecycleState(id, LifecycleState.READY)
        }

        val searches = mutableListOf<String>()

        /** The title that is found when no show has the searched one. */
        var inexactResult: String? = null

        /** Runs an identify job for [id], the provider knows shows by their exact title. */
        suspend fun identify(
            id: MediaLinkId,
            chosen: String? = null,
            episodes: List<String> = emptyList(),
        ): WorkerOutcome<JobResult> {
            val provider = object : MetadataProvider by SearchOnlyProvider(emptyList()) {
                override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
                    val title = query.text.orEmpty()
                    searches += title
                    val shows = listOfNotNull(title, inexactResult).firstNotNullOfOrNull { known ->
                        db
                            .selectFrom(METADATA)
                            .where(METADATA.TITLE.eq(known))
                            .fetch()
                            .sortedByDescending { it.firstAvailableAt?.toString()?.startsWith(query.year.toString()) == true }
                            .ifEmpty { null }
                    }
                    return WorkerOutcome.Success(
                        shows.orEmpty().map {
                            ProviderMatch(
                                ProviderId("wire"),
                                RemoteId.parseOrThrow(it.remoteId!!),
                                MediaKind.TV,
                                it.title!!,
                                it.firstAvailableAt
                                    ?.toString()
                                    ?.take(4)
                                    ?.toIntOrNull(),
                            )
                        },
                    )
                }
            }
            val (identifier, jobDao, queue) = makeIdentifier(provider)
            queue.submit(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = id.value,
                    targetPath = "/x/${id.value}",
                    payload = chosen?.let {
                        JobPayload
                            .ManualMatch(
                                RemoteId.parseOrThrow(it),
                                episodes.map(RemoteId::parseOrThrow),
                            ).encode()
                    },
                    nextAttemptAt = 0,
                ),
            )
            val job = queue.claimNext(Stage.IDENTIFY, "test")!!
            return identifier.run(job).also { outcome ->
                when (outcome) {
                    is WorkerOutcome.Success -> jobDao.complete(job.row.id, 1, outcome.value)
                    is WorkerOutcome.Failure -> jobDao.cancel(job.row.id, 1)
                }
            }
        }

        /** Like [identify], but the show is loaded again without any news when that is needed first. */
        suspend fun identifyReloaded(
            id: MediaLinkId,
            chosen: String? = null,
            episodes: List<String> = emptyList(),
        ): WorkerOutcome<JobResult> {
            val outcome = identify(id, chosen, episodes)
            val (identifier, jobDao, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))
            val refresh = queue.claimNext(Stage.REFRESH_METADATA, "test") ?: return outcome
            jobDao.complete(refresh.row.id, 1)
            val job = queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull()
            return identifier.run(job).also { reloaded ->
                when (reloaded) {
                    is WorkerOutcome.Success -> {
                        jobDao.complete(job.row.id, 1, reloaded.value)
                    }

                    is WorkerOutcome.Failure -> {
                        jobDao.fail(job.row.id, "", 1, terminal = true, problem = reloaded.toProblem(Stage.IDENTIFY))
                    }
                }
            }
        }

        suspend fun showOf(id: MediaLinkId) = mediaLinkDao.findById(id)!!.rootMetadataId

        fun WorkerOutcome<JobResult>.isUncertain(): Boolean =
            (this as? WorkerOutcome.Success)?.value?.problem?.code == ProblemCode.UNCERTAIN_MATCH

        beforeTest {
            searches.clear()
            inexactResult = null
        }

        listOf(
            "season packs in a root" to listOf(
                "/tv/Dark.S01.1080p.WEB-DL/Dark.S01E01.mkv" to "Dark",
                "/tv/Ozark.S01.1080p.WEB-DL/Ozark.S01E01.mkv" to "Ozark",
            ),
            "folders of single episodes in a root" to listOf(
                "/tv/Dark.S01E01.1080p/Dark.S01E01.mkv" to "Dark",
                "/tv/Ozark.S01E01.1080p/Ozark.S01E01.mkv" to "Ozark",
            ),
            "shows with the number of the season in their names" to listOf(
                "/tv/9-1-1/S01E01.mkv" to "9-1-1",
                "/tv/9-1-1 Lone Star/S01E01.mkv" to "9-1-1 Lone Star",
            ),
            "a season pack in a category with the name of a show" to listOf(
                "/tv/Drama/Dark.S01.1080p/Dark.S01E01.mkv" to "Dark",
                "/tv/Drama/Ozark.S01.1080p/Ozark.S01E01.mkv" to "Ozark",
            ),
            "folders in a season folder" to listOf(
                "/tv/Dark/Season 1/Disc 1/S01E01.mkv" to "Dark",
                "/tv/Dark/Season 1/Disc 2/S01E02.mkv" to "Dark",
                "/tv/Dark/S01/DVD1/S01E03.mkv" to "Dark",
                "/tv/Ozark/Season 1/Extras/S00E01.mkv" to "Ozark",
                "/tv/Ozark/Season 1/1080p/S01E01.mkv" to "Ozark",
                "/tv/Ozark/Season 1/720p/S01E01.mkv" to "Ozark",
            ),
            "seasons with the name of their show" to listOf(
                "/tv/Dark/Dark Season 1/S01E01.mkv" to "Dark",
                "/tv/Ozark Season 1/S01E01.mkv" to "Ozark",
                "/tv/24 Season 1/S01E01.mkv" to "24",
                "/tv/9-1-1/S01.1080p.WEB-GRP/9-1-1.S01E01.mkv" to "9-1-1",
            ),
        ).forEach { (name, files) ->
            test("$name are matched to their shows") {
                val shows = (files.map { it.second } + listOf("Drama", "Season 1", "Disc 1"))
                    .distinct()
                    .mapIndexed {
                        index,
                        title,
                        ->
                        title to seedShow(title, "wire:tv:$index").also { addEpisode(it, season = 0, number = 1) }
                    }.toMap()
                val ids = files.map { (path, _) -> seedEpisodeFile(path) }

                val outcomes = ids.map { identify(it) }

                ids.map { showOf(it) } shouldBe files.map { (_, title) -> shows[title] }
                outcomes.any { it.isUncertain() }.shouldBeFalse()
                searches.filter { it in listOf("Season 1", "Disc 1", "1080p", "720p") } shouldBe emptyList()
            }
        }

        listOf(
            "/media/tv/Dark.S01.1080p/Dark.S01E01.mkv",
            "/media/tv/Dark/S01E01.mkv",
            "/media/tv/Dark/Staffel 1/S01E01.mkv",
        ).forEach { path ->
            test("$path doesn't follow a neighbor whose folder has another name than its show") {
                val moneyHeist = seedShow("Money Heist", "wire:tv:1")
                val dark = seedShow("Dark", "wire:tv:2")
                linkTo(seedEpisodeFile("/media/tv/Haus des Geldes/S01E01.mkv", root = "/media"), moneyHeist)
                val file = seedEpisodeFile(path, root = "/media")

                identify(file).isUncertain().shouldBeFalse()

                showOf(file) shouldBe dark
            }
        }

        test("shows without season folders in one root are matched separately") {
            val first = seedShow("First Show", "wire:tv:1")
            val second = seedShow("Second Show", "wire:tv:2")
            val firstFile = seedEpisodeFile("/tv/First Show/First Show - S01E01.mkv")
            val secondFile = seedEpisodeFile("/tv/Second Show/Second Show - S01E01.mkv")

            identify(firstFile).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
            identify(secondFile).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

            showOf(firstFile) shouldBe first
            showOf(secondFile) shouldBe second
        }

        listOf(
            "/tv/24/S01E01.mkv" to "24",
            "/tv/24/Season 1/S01E01.mkv" to "24",
            "/tv/Drama/24/Season 1/S01E01.mkv" to "24",
            "/tv/Drama/My Show/S01E01.mkv" to "My Show",
            "/tv/My Show/01/S01E01.mkv" to "My Show",
            "/tv/My Show/S01/S01E01.mkv" to "My Show",
            "/tv/My Show/Specials/S01E01.mkv" to "My Show",
            "/tv/My Show/My.Show.S01.1080p.WEB/My.Show.S01E01.mkv" to "My Show",
            "/tv/My Show/Season 1/My.Show.S01E01.1080p/My.Show.S01E01.mkv" to "My Show",
            "/tv/My Show/Season 01 (1999)/S01E01.mkv" to "My Show",
            "/tv/My Show/Staffel 1/S01E01.mkv" to "My Show",
            "/tv/My Show/1. évad/S01E01.mkv" to "My Show",
            "/tv/My Show/Book 1 - Water/S01E01.mkv" to "My Show",
            "/tv/My Show/Staffel 1-2/S01E01.mkv" to "My Show",
            "/tv/My Show/Bonus/S00E01.mkv" to "My Show",
            "/tv/My Show/Staffel 1/Staffel 1 - S01E01.mkv" to "My Show",
            "/tv/My Show/Specials/Specials - S00E01.mkv" to "My Show",
            "/tv/My Show/Miniseries/My Show - S01E01.mkv" to "My Show",
            "/tv/Drama/My Show/My.Show.S01E01.mkv" to "My Show",
            "/tv/Drama/24/S01E01.mkv" to "24",
            "/tv/Drama/9-1-1/S01E01.mkv" to "9-1-1",
            "/tv/Extras/S01E01.mkv" to "Extras",
            "/tv/Extras/Season 1/S01E01.mkv" to "Extras",
            "/tv/Comedy/Extras/Season 1/S01E01.mkv" to "Extras",
            "/tv/Comedy/Extras/Extras - S01E01.mkv" to "Extras",
            "/tv/Specials/Staffel 1/S01E01.mkv" to "Specials",
        ).forEach { (path, title) ->
            test("the show of $path is $title") {
                val showId = seedShow(title, "wire:tv:1")
                addEpisode(showId, season = 0, number = 1)
                // Another show next to it must not be reused.
                val other = seedShow("Other", "wire:tv:2")
                linkTo(seedEpisodeFile("/tv/Other/S01E01.mkv"), other)
                linkTo(seedEpisodeFile("/tv/Drama/Other/S01E01.mkv"), other)
                val file = seedEpisodeFile(path)

                identify(file).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                showOf(file) shouldBe showId
                searches.first() shouldBe title
            }
        }

        listOf(
            "/tv/Show - S01E01.mkv",
            "/tv/Season 1/S01E01.mkv",
            "/tv/Season 1 (1080p)/S01E01.mkv",
            "/tv/Specials/S00E01.mkv",
            "/tv/Series 7/Season 1/S01E01.mkv",
        ).forEach { path ->
            test("$path has no show folder, so it doesn't match") {
                val other = seedShow("Other", "wire:tv:2")
                linkTo(seedEpisodeFile("/tv/Other/S01E01.mkv"), other)
                val file = seedEpisodeFile(path)

                identify(file)
                    .shouldBeInstanceOf<WorkerOutcome.Failure.Problem>()
                    .code shouldBe ProblemCode.NO_MATCH

                showOf(file) shouldBe null
                searches shouldBe emptyList()
            }
        }

        test("the folder of a nested root is not a show") {
            val file = seedEpisodeFile("/tv/anime/S01E01.mkv", root = "/tv/anime")
            identify(file).shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().code shouldBe ProblemCode.NO_MATCH
        }

        test("a wrong link of the folder is kept, but not used for new files") {
            val first = seedShow("First Show", "wire:tv:1")
            val second = seedShow("Second Show", "wire:tv:2")
            linkTo(seedEpisodeFile("/tv/First Show/S01E01.mkv"), first)
            val wrong = seedEpisodeFile("/tv/Second Show/S01E01.mkv")
            linkTo(wrong, first)
            val files = (2..3).map { seedEpisodeFile("/tv/Second Show/S01E0$it.mkv") }

            files.forEach { identify(it).shouldBeInstanceOf<WorkerOutcome.Success<*>>() }

            files.map { showOf(it) } shouldBe listOf(second, second)
            showOf(wrong) shouldBe first
            searches shouldBe listOf("Second Show")
        }

        test("a wrong link to a show of the same name from another year is not used for new files") {
            val old = seedShow("My Show", "wire:tv:1", year = 1990)
            linkTo(seedEpisodeFile("/tv/My Show (1990)/S01E01.mkv"), old)
            linkTo(seedEpisodeFile("/tv/My Show (2020)/S01E01.mkv"), old)
            val file = seedEpisodeFile("/tv/My Show (2020)/S01E02.mkv")

            identify(file)

            searches shouldBe listOf("My Show")
        }

        test("a show that was chosen by hand is used for new files of its folder") {
            val show = seedShow("Attack on Titan", "wire:tv:1")
            linkTo(seedEpisodeFile("/tv/Shingeki no Kyojin/S01E01.mkv"), show)
            val file = seedEpisodeFile("/tv/Shingeki no Kyojin/S01E02.mkv")

            identify(file).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value.problem shouldBe null

            showOf(file) shouldBe show
            searches shouldBe emptyList()
        }

        listOf("Season One", "Erste Staffel", "Miniseries", "Disc 2").forEach { season ->
            test("the folder above $season is searched when that isn't a show") {
                val show = seedShow("My Show", "wire:tv:1")
                val file = seedEpisodeFile("/tv/My Show/$season/S01E01.mkv")

                identify(file).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value.problem shouldBe null

                showOf(file) shouldBe show
            }
        }

        test("a show in a folder that isn't known as a category yet is found") {
            val show = seedShow("My Show", "wire:tv:1")
            seedShow("Drama", "wire:tv:2")
            val file = seedEpisodeFile("/tv/Drama/My Show/S01E01.mkv")

            identify(file).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

            showOf(file) shouldBe show
        }

        listOf(
            listOf("Staffel 1", "Staffel 2", "Staffel 3"),
            listOf("Erste Staffel", "Zweite Staffel", "Dritte Staffel"),
        ).forEach { (first, second, third) ->
            listOf("Dark (2017)" to "Dark", "Shingeki no Kyojin" to "Attack on Titan").forEach { (folder, title) ->
                test("$third of $folder follows the seasons that are linked to $title") {
                    val show = seedShow(title, "wire:tv:1", year = 2017)
                    addEpisode(show, season = 3, number = 1)
                    linkTo(seedEpisodeFile("/tv/$folder/$first/S01E01.mkv"), show)
                    linkTo(seedEpisodeFile("/tv/$folder/$second/S02E01.mkv"), show)
                    val file = seedEpisodeFile("/tv/$folder/$third/S03E01.mkv")

                    identify(file).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value.problem shouldBe null

                    showOf(file) shouldBe show
                    searches shouldBe emptyList()
                }
            }
        }

        test("a season with an unusual name doesn't follow the folder next to it") {
            val show = seedShow("Attack on Titan", "wire:tv:1")
            addEpisode(show, season = 2, number = 1)
            linkTo(seedEpisodeFile("/tv/Shingeki no Kyojin/Marley/S01E01.mkv"), show)
            val file = seedEpisodeFile("/tv/Shingeki no Kyojin/Paradis/S02E01.mkv")

            identify(file)

            showOf(file) shouldBe null
            searches shouldBe listOf("Paradis", "Shingeki no Kyojin")
        }

        test("a file that follows an uncertain match is flagged until that is confirmed") {
            val show = seedShow("Attack on Titan", "wire:tv:1")
            inexactResult = "Attack on Titan"
            val (first, second, third) = (1..3).map { seedEpisodeFile("/tv/Shingeki no Kyojin/S01E0$it.mkv") }

            identify(first).isUncertain().shouldBeTrue()
            identify(second).isUncertain().shouldBeTrue()
            val jobDao = SqliteJobDao(db)
            val problem = jobDao
                .itemDetail(first)!!
                .summary.problems
                .single()
            jobDao.dismissProblem(problem.id, null, 1).shouldBeTrue()
            identify(third).isUncertain().shouldBeFalse()

            listOf(first, second, third).map { showOf(it) }.toSet() shouldBe setOf(show)
            searches shouldBe listOf("Shingeki no Kyojin")
        }

        test("a new season of a root that is the folder of one show follows the other seasons") {
            val show = seedShow("Dark", "wire:tv:1")
            addEpisode(show, season = 2, number = 1)
            linkTo(seedEpisodeFile("/dark/Staffel 1/S01E01.mkv", root = "/dark"), show)
            val file = seedEpisodeFile("/dark/Staffel 2/S02E01.mkv", root = "/dark")

            identify(file).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

            showOf(file) shouldBe show
        }

        test("a new show in a category doesn't follow the show next to it") {
            val other = seedShow("Attack on Titan", "wire:tv:1")
            linkTo(seedEpisodeFile("/tv/Anime/Shingeki no Kyojin/S01E01.mkv"), other)
            val file = seedEpisodeFile("/tv/Anime/Unknown/S01E01.mkv")

            identify(file)

            showOf(file) shouldBe null
        }

        test("a wrong link to a show whose title is a part of the folder's name is not used for new files") {
            val ncis = seedShow("NCIS", "wire:tv:1", year = 2003)
            val losAngeles = seedShow("NCIS Los Angeles", "wire:tv:2")
            linkTo(seedEpisodeFile("/tv/NCIS/S01E01.mkv"), ncis)
            linkTo(seedEpisodeFile("/tv/NCIS Los Angeles/S01E01.mkv"), ncis)
            val file = seedEpisodeFile("/tv/NCIS Los Angeles/S01E02.mkv")

            identify(file).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

            showOf(file) shouldBe losAngeles
        }

        listOf(
            "/tv-4k/Shingeki no Kyojin" to "/tv-4k",
            "/tv-4k/Attack on Titan" to "/tv-4k",
            "/tv/4K/Shingeki no Kyojin" to "/tv/4K",
        ).forEach { (folder, root) ->
            test("a show that was chosen by hand is used when it is in $folder too") {
                val show = seedShow("Attack on Titan", "wire:tv:1")
                linkTo(seedEpisodeFile("/tv/Shingeki no Kyojin/S01E01.mkv"), show)
                linkTo(seedEpisodeFile("$folder/S01E01.mkv", root), show)
                val file = seedEpisodeFile("/tv/Shingeki no Kyojin/S01E02.mkv")

                identify(file).shouldBeInstanceOf<WorkerOutcome.Success<*>>()

                showOf(file) shouldBe show
                searches shouldBe emptyList()
            }
        }

        // Whatever the provider answers, a wrong show is never linked without a flag.
        mapOf(
            "flat packs" to listOf(
                "/tv/Dark.S01.1080p.WEB-DL-GRP/Dark.S01E01.mkv" to "Dark",
                "/tv/Dark.S02.1080p/Dark.S02E01.mkv" to "Dark",
                "/tv/24.S01.720p/24.S01E01.mkv" to "24",
                "/tv/1923.S01.2160p.WEB/1923.S01E01.mkv" to "1923",
                "/tv/The.100.S01.1080p/The.100.S01E01.mkv" to "The 100",
                "/tv/9-1-1.S01.1080p/9-1-1.S01E01.mkv" to "9-1-1",
                "/tv/9-1-1.Lone.Star.S01.1080p/9-1-1.Lone.Star.S01E01.mkv" to "9-1-1 Lone Star",
            ),
            "numbers with seasons" to listOf(
                "/tv/24/Season 1/S01E01.mkv" to "24",
                "/tv/24/Season 2/S02E01.mkv" to "24",
                "/tv/1923/Season 1/S01E01.mkv" to "1923",
                "/tv/The 100/01/S01E01.mkv" to "The 100",
                "/tv/9-1-1/1/S01E01.mkv" to "9-1-1",
                "/tv/9-1-1/2/S02E01.mkv" to "9-1-1",
            ),
            "numbers in a category" to listOf(
                "/tv/Drama/24/S01E01.mkv" to "24",
                "/tv/Drama/1923/S01E01.mkv" to "1923",
                "/tv/Drama/9-1-1/S01E01.mkv" to "9-1-1",
                "/tv/Drama/9-1-1 Lone Star/S01E01.mkv" to "9-1-1 Lone Star",
                "/tv/Drama/The 100/The.100.S01E01.mkv" to "The 100",
            ),
            "category files" to listOf(
                "/tv/Drama/Dark.S01E01.mkv" to "Dark",
                "/tv/Drama/Ozark.S01E01.mkv" to "Ozark",
                "/tv/Drama/Drama - S01E01.mkv" to "Drama",
            ),
            "category with unknown" to listOf(
                "/tv/Drama/Unbekannt/S01E01.mkv" to "",
                "/tv/Drama/Unbekannt/Season 1/S01E02.mkv" to "",
                "/tv/Comedy/Nobody Knows/Nobody.Knows.S01E01.mkv" to "",
            ),
            "category episodes" to listOf(
                "/tv/Drama/Dark.S01E01.1080p/Dark.S01E01.mkv" to "Dark",
                "/tv/Drama/Ozark.S01E01.1080p/S01E01.mkv" to "Ozark",
                "/tv/Drama/Ozark.S01E02.1080p/ozk-s01e02.mkv" to "Ozark",
            ),
            "episode folders in show" to listOf(
                "/tv/Dark/Dark.S01E01.1080p/Dark.S01E01.mkv" to "Dark",
                "/tv/Dark/Season 1/Dark.S01E02.1080p/S01E02.mkv" to "Dark",
                "/tv/Ozark/Season 1/Pilot - S01E01/S01E01.mkv" to "Ozark",
            ),
            "german" to listOf(
                "/tv/Dark/Staffel 1/S01E01.mkv" to "Dark",
                "/tv/Dark/Staffel 2/S02E01.mkv" to "Dark",
                "/tv/Ozark/Erste Staffel/S01E01.mkv" to "Ozark",
                "/tv/Ozark/Zweite Staffel/S02E01.mkv" to "Ozark",
                "/tv/24/1. Staffel/S01E01.mkv" to "24",
            ),
            "unknown language" to listOf(
                "/tv/Dark/1 Kausia/S01E01.mkv" to "Dark",
                "/tv/Dark/Tuotantokausi 1/S01E02.mkv" to "Dark",
                "/tv/Drama/Dark/Tuotantokausi 1/S01E03.mkv" to "Dark",
            ),
            "subtitled seasons" to listOf(
                "/tv/Dark/Season 1 - Water/S01E01.mkv" to "Dark",
                "/tv/Dark/Season 2 - Asylum/Dark - S02E01.mkv" to "Dark",
                "/tv/Ozark/Book 1 - Water/S01E01.mkv" to "Ozark",
            ),
            "season names shows" to listOf(
                "/tv/Dark/Water/S01E01.mkv" to "Dark",
                "/tv/Dark/Water/S01E02.mkv" to "Dark",
            ),
            "nested season extras" to listOf(
                "/tv/Dark/Season 1/Extras/S00E01.mkv" to "Dark",
                "/tv/Dark/Season 1/Extras/S01E01.mkv" to "Dark",
                "/tv/Dark/Extras/S01E02.mkv" to "Dark",
                "/tv/Dark/Extras/Season 1/S01E02.mkv" to "Dark",
                "/tv/Dark/Extras/S00E01.mkv" to "Dark",
            ),
            "extras show" to listOf(
                "/tv/Extras/S01E01.mkv" to "Extras",
                "/tv/Comedy/Extras/S01E01.mkv" to "Extras",
                "/tv/Comedy/Extras/Season 1/S01E02.mkv" to "Extras",
                "/tv/Comedy/Extras/Extras - S01E01.mkv" to "Extras",
            ),
            "discs" to listOf(
                "/tv/Dark/Season 1/Disc 1/S01E01.mkv" to "Dark",
                "/tv/Dark/S01/DVD2/S01E02.mkv" to "Dark",
                "/tv/Ozark/Disc 1/S01E01.mkv" to "Ozark",
                "/tv/Drama/24/Season 1/CD 1/S01E01.mkv" to "24",
                "/tv/Drama/Ozark/1080p/S01E01.mkv" to "Ozark",
            ),
            "stray seasons" to listOf(
                "/tv/Season 1/S01E01.mkv" to "",
                "/tv/Season 1/Disc 1/S01E02.mkv" to "",
                "/tv/Dark/S01E01.mkv" to "Dark",
                "/tv/Season 2/S02E01.mkv" to "",
                "/tv/1080p/S01E01.mkv" to "",
            ),
            "titled stray seasons" to listOf(
                "/tv/Season 1/Dark.S01E01.mkv" to "Dark",
                "/tv/Season 1/Ozark.S01E01.mkv" to "Ozark",
            ),
            "years" to listOf(
                "/tv/Battlestar Galactica/Battlestar Galactica (1978)/Battlestar Galactica - S01E01.mkv" to "Battlestar Galactica@1978",
                "/tv/Battlestar Galactica/Battlestar Galactica (2003)/Battlestar Galactica - S01E01.mkv" to "Battlestar Galactica@2003",
                "/tv/Battlestar Galactica/Battlestar Galactica (2003)/S01E02.mkv" to "Battlestar Galactica@2003",
            ),
            "years in files" to listOf(
                "/tv/Battlestar Galactica/Battlestar.Galactica.1978.S01E01.mkv" to "Battlestar Galactica@1978",
                "/tv/Battlestar Galactica/Battlestar.Galactica.2003.S01E01.mkv" to "Battlestar Galactica@2003",
            ),
            "spin-off in the wrong folder" to listOf(
                "/tv/9-1-1/9-1-1.S01E01.mkv" to "9-1-1",
                "/tv/9-1-1/9-1-1.Lone.Star.S01E01.mkv" to "9-1-1 Lone Star",
                "/tv/9-1-1/9-1-1.Lone.Star.S01E02.mkv" to "9-1-1 Lone Star",
            ),
            "downloads" to listOf(
                "/tv/Downloads/Dark.S01E01.mkv" to "Dark",
                "/tv/Downloads/Ozark.S01E01.mkv" to "Ozark",
                "/tv/Downloads/Dark.S01E02.mkv" to "Dark",
                "/tv/Downloads/24.S01E01.mkv" to "24",
            ),
            "show called like its neighbor" to listOf(
                "/tv/Drama/S01E01.mkv" to "Drama",
                "/tv/Drama/Extras/S01E01.mkv" to "Extras",
                "/tv/Drama/Dark/S01E01.mkv" to "Dark",
                "/tv/Drama/Season 1/S01E02.mkv" to "Drama",
                "/tv/Drama/24/S01E02.mkv" to "24",
            ),
            "arc folders" to listOf(
                "/tv/Naruto/Shippuden/S01E01.mkv" to "Naruto",
                "/tv/Naruto/Arc 1/S01E02.mkv" to "Naruto",
                "/tv/Naruto/Cour 2/S01E03.mkv" to "Naruto",
            ),
            "titles in front" to listOf(
                "/tv/Dark/Season 1/Pilot - S01E01.mkv" to "Dark",
                "/tv/Dark/Season 1/S01E02 - Ozark.mkv" to "Dark",
                "/tv/Dark/Season 1/Water - S01E03.mkv" to "Dark",
            ),
        ).forEach { (name, files) ->
            listOf(null, "Random Show").forEach { inexact ->
                test(
                    "$name have no wrong show without a flag, the provider ${if (inexact == null) "finds" else "doesn't only find"} exact titles",
                ) {
                    val titles = listOf(
                        "Dark",
                        "Ozark",
                        "24",
                        "1923",
                        "The 100",
                        "9-1-1",
                        "9-1-1 Lone Star",
                        "Naruto",
                        "Drama",
                        "Comedy",
                        "Extras",
                        "Specials",
                        "Season 1",
                        "Staffel 1",
                        "Water",
                        "Pilot",
                        "Series",
                        "Random Show",
                    )
                    val shows = titles.associateWith { seedShow(it, "wire:tv:${titles.indexOf(it)}") } +
                        listOf(1978, 2003).associate {
                            "Battlestar Galactica@$it" to seedShow("Battlestar Galactica", "wire:tv:$it", year = it)
                        }
                    shows.values.forEach { show ->
                        addEpisode(show, season = 0, number = 1)
                        addEpisode(show, season = 2, number = 1)
                    }
                    inexactResult = inexact

                    val wrong = files.filter { (path, title) ->
                        val file = seedEpisodeFile(path)
                        val uncertain = identify(file).isUncertain()
                        val found = showOf(file)
                        found != null && found != shows[title] && !uncertain
                    }

                    wrong shouldBe emptyList()
                }
            }
        }

        test("retrying a failed file keeps the title it is linked to") {
            val first = seedShow("First Show", "wire:tv:1")
            seedShow("Second Show", "wire:tv:2")
            val file = seedEpisodeFile("/tv/Second Show/S01E01.mkv")
            linkTo(file, first)
            mediaLinkDao.setLifecycleState(file, LifecycleState.FAILED)

            identify(file).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value.change shouldBe null

            showOf(file) shouldBe first
            mediaLinkDao.getLifecycleState(file) shouldBe LifecycleState.MATCHED
            SqliteJobDao(db)
                .listByTarget(TargetKind.MEDIA_LINK.name, file.value)
                .count { it.stage == Stage.ANALYZE } shouldBe 1
        }

        // ---- which episodes ----------------------------------------------------

        /** Like `1x01 1x02`. */
        suspend fun episodesOf(id: MediaLinkId): String {
            val ids = listOfNotNull(mediaLinkDao.findById(id)!!.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(id)
            return ids
                .map { metadataDao.find(it)!! }
                .joinToString(" ") { "${it.parentIndex}x${it.index.toString().padStart(2, '0')}" }
        }

        /** Shows with three episodes in the seasons 0 to 2, the ones of "Airing" are a week, or only a day, apart. */
        suspend fun seedSeasons() {
            listOf("Dark", "24", "Extras").forEachIndexed { index, title ->
                val show = seedShow(title, "wire:tv:$index")
                (1..3).forEach { number ->
                    addEpisode(show, season = 0, number)
                    addEpisode(show, season = 2, number)
                }
            }
            seedShow("Single", "wire:tv:10")
            val long = seedShow("Long", "wire:tv:12", episodes = 1..10)
            (1..3).forEach { addEpisode(long, season = 2, it) }
            val airing = seedShow("Airing", "wire:tv:11", episodes = IntRange.EMPTY)
            listOf("01", "08", "10", "12", "20", "20", "30").forEachIndexed { index, day ->
                addEpisode(airing, season = 2024, index + 1, airedAt = "2024-03-${day}T00:00:00Z")
            }
        }

        mapOf(
            "/tv/Dark/Season 1/Dark.S01E01E02.mkv" to "1x01 1x02",
            "/tv/Dark/Dark.S02E01-E03.mkv" to "2x01 2x02 2x03",
            "/tv/Dark/Dark 1x02-03.mkv" to "1x02 1x03",
            "/tv/Dark/Dark.S01E03-E04.mkv" to "1x03?",
            "/tv/Dark/Dark.S01E04-E05.mkv" to "",
            "/tv/Dark/Season 2/02 - Title.mkv" to "2x02",
            "/tv/Dark/Season 2/2.mkv" to "2x02",
            "/tv/Dark/2nd Season/02.mkv" to "2x02",
            "/tv/Dark/Dark S01-S02/Dark - 02.mkv" to "1x02?",
            "/tv/Dark/Season 2/Disc 1/01-02.mkv" to "2x01 2x02",
            "/tv/Dark/Season 2/Dark - 04.mkv" to "2x01?",
            "/tv/Long/Season 2/Long - 04.mkv" to "",
            "/tv/Long/Season 2/Long - 11.mkv" to "2x01?",
            "/tv/Long/Season 2/Long - 10-11.mkv" to "",
            "/tv/Long/Long - 11.mkv" to "2x01?",
            "/tv/Dark/Dark.S01E01-02-03.mkv" to "1x01 1x02 1x03",
            "/tv/Dark/Dark S02 1080p/Dark - 02.mkv" to "2x02",
            "/tv/[Group] Dark S2 (BD 1080p)/[Group] Dark - 02 [1080p].mkv" to "2x02",
            "/tv/[Group] Dark (01-12) [1080p]/[Group] Dark - 02 [1080p].mkv" to "1x02?",
            "/tv/Dark/Dark - 05.mkv" to "2x02?",
            "/tv/Dark/Dark - 07.mkv" to "",
            "/tv/Dark/Dark - 00.mkv" to "",
            "/tv/Dark/Specials/02.mkv" to "0x02?",
            "/tv/Dark/Specials/04.mkv" to "",
            "/tv/Dark/Extras/02.mkv" to "",
            "/tv/Dark/Season 1/Featurettes/02.mkv" to "",
            "/tv/Extras/02.mkv" to "1x02?",
            "/tv/24/02.mkv" to "1x02?",
            "/tv/24/Season 2/24 - 02.mkv" to "2x02",
            "/tv/Single/[Group] Single - 02v2 [1080p][ABCD1234].mkv" to "1x02",
            "/tv/Single/Single - 04.mkv" to "",
            "/tv/Airing/Airing.2024.03.08.1080p.mkv" to "2024x02",
            "/tv/Airing/Season 2024/Airing - 2024-03-08.mkv" to "2024x02",
            "/tv/Airing/2024/2024-03-08.mkv" to "2024x02",
            // One day off, but not when both neighbors fit or a newer one isn't known yet.
            "/tv/Airing/Airing.2024.03.02.mkv" to "2024x01?",
            "/tv/Airing/Airing.2024.03.09.mkv" to "",
            "/tv/Airing/Airing.2024.03.31.mkv" to "",
            "/tv/Airing/Airing.2024.03.15.mkv" to "",
            "/tv/Airing/Airing.2024.03.20.mkv" to "2024x05?",
        ).forEach { (path, expected) ->
            test("$path has ${expected.ifEmpty { "no known episode" }}") {
                seedSeasons()
                val file = seedEpisodeFile(path)

                val outcome = identifyReloaded(file)

                episodesOf(file) + (if (outcome.isUncertain()) "?" else "") shouldBe expected
            }
        }

        test("episodes with other numbers keep the show of their folder") {
            seedSeasons()
            listOf("/tv/Dark/S01E01.mkv", "/tv/Dark/Season 2/02.mkv", "/tv/Dark/Dark - 03.mkv").forEach { path ->
                val file = seedEpisodeFile(path)
                identify(file)
                metadataDao.find(showOf(file)!!)!!.title shouldBe "Dark"
            }
        }

        test("an episode of a later season is found once its metadata knows it") {
            seedSeasons()
            val file = seedEpisodeFile("/tv/Long/Season 2/Long - 04.mkv")
            // The show is loaded again first.
            identify(file).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value shouldBe JobResult.None

            addEpisode(metadataDao.findByRemoteId("wire:tv:12")!!.id, season = 2, 4)
            identify(file)
            episodesOf(file) shouldBe "2x04"
        }

        test("a better version with another name gets the position of the deleted file") {
            seedShow("Dark", "wire:tv:1")
            val library = TestLibrary(db)
            val user = library.addUser("user")
            val old = seedEpisodeFile("/tv/Dark/Dark.S01E01.WEBDL-1080p.mkv")
            identify(old)
            val episode = mediaLinkDao.findById(old)!!.metadataId.shouldNotBeNull()
            library.addPosition(user, episode)

            val better = seedEpisodeFile("/tv/Dark/Dark.S01E01.Bluray-2160p.mkv")
            fs.getPath("/tv/Dark/Dark.S01E01.WEBDL-1080p.mkv").deleteExisting()
            mediaLinkDao.markMissing(listOf("/tv/Dark/Dark.S01E01.WEBDL-1080p.mkv"), 1)
            identify(better)

            PlaybackStatesDao(db).findByUserIdAndMetadataId(user, episode, ContentAccess.All).shouldNotBeNull().mediaLinkId shouldBe better
        }

        test("a file is matched again to a single episode and back") {
            seedSeasons()
            val file = seedEpisodeFile("/tv/Dark/Dark.S01E01-E02.mkv")
            identify(file)
            episodesOf(file) shouldBe "1x01 1x02"

            identify(file, chosen = "wire:tv:0-1-1").shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            episodesOf(file) shouldBe "1x01"

            // Only a show or season is chosen, the name tells the rest.
            identify(file, chosen = "wire:tv:0-2").shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            episodesOf(file) shouldBe "2x01 2x02"
            identify(file, chosen = "wire:tv:0").shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            episodesOf(file) shouldBe "1x01 1x02"
        }

        test("a show that the user chose stays when the episode is missing, so that later attempts look for it there") {
            val old = seedShow("Old Show", "wire:tv:1")
            val chosen = seedShow("Chosen Show", "wire:tv:2", episodes = 1..2)
            val byName = seedEpisodeFile("/tv/Old Show/S01E03.mkv")
            val byNumber = seedEpisodeFile("/tv/Old Show/S01E01.mkv")
            val nameless = seedEpisodeFile("/tv/Old Show/Nameless.mkv")
            listOf(byName to 3, byNumber to 1, nameless to 2).forEach { (file, episode) -> linkTo(file, old, episode) }

            suspend fun WorkerOutcome<JobResult>.shouldNeedEpisode(file: MediaLinkId) {
                shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().code shouldBe ProblemCode.NEEDS_EPISODE
                showOf(file) shouldBe chosen
                mediaLinkDao.findById(file)!!.metadataId shouldBe null
                mediaLinkDao.getLifecycleState(file) shouldBe LifecycleState.FAILED
            }
            listOf(byName to "wire:tv:2", byNumber to "wire:tv:2-1-9", nameless to "wire:tv:2").forEach { (file, choice) ->
                identifyReloaded(file, choice).shouldNeedEpisode(file)
                identifyReloaded(file).shouldNeedEpisode(file)
            }

            listOf(3, 9).forEach { addEpisode(chosen, season = 1, it) }
            listOf(byName to "1x03", byNumber to "1x09").forEach { (file, episode) ->
                identify(file).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value.problem shouldBe null
                episodesOf(file) shouldBe episode
                showOf(file) shouldBe chosen
                mediaLinkDao.findById(file)!!.chosenAt.shouldNotBeNull()
            }
        }

        test("the episode in a chosen show is uncertain when the chosen number isn't known anymore") {
            val old = seedShow("Old Show", "wire:tv:1")
            val chosen = seedShow("Chosen Show", "wire:tv:2")
            val file = seedEpisodeFile("/tv/Old Show/S01E01.mkv")
            linkTo(file, old)
            identifyReloaded(file, "wire:tv:2-1-9").shouldBeInstanceOf<WorkerOutcome.Failure.Problem>()
            db.execute("UPDATE media_link_problem SET code = 'PROVIDER_UNAVAILABLE'")

            identify(file).isUncertain().shouldBeTrue()
            showOf(file) shouldBe chosen
        }

        test("exactly the chosen episodes are used, whatever their numbers and the name of the file") {
            val showId = seedShow("Dark", "wire:tv:2")
            // The show is arranged differently here than the ids of its episodes tell.
            db.execute("UPDATE metadata SET parent_index = 4, \"index\" = 7 WHERE remote_id = 'wire:tv:2-1-2'")
            db.execute("UPDATE metadata SET \"index\" = 2 WHERE remote_id = 'wire:tv:2-1-3'")
            val file = seedEpisodeFile("/tv/Dark/S01E01.mkv")
            val trailer = seedEpisodeFile("/tv/Dark/S01E01-trailer.mkv")

            identify(file, "wire:tv:2", listOf("wire:tv:2-1-2")).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            episodesOf(file) shouldBe "4x07"
            identify(file, "wire:tv:2", listOf("wire:tv:2-1-2", "wire:tv:2-1-1")).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            episodesOf(file) shouldBe "1x01 4x07"
            identify(trailer, "wire:tv:2", listOf("wire:tv:2-1-3")).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            episodesOf(trailer) shouldBe "1x02"
            mediaLinkDao.findById(trailer)!!.chosenAt.shouldNotBeNull()
            showOf(trailer) shouldBe showId

            // Only the show makes it an extra again.
            identify(trailer, "wire:tv:2").shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            mediaLinkDao.findById(trailer)!!.run { listOf(extraType, metadataId, rootMetadataId) } shouldBe
                listOf(ExtraType.TRAILER.name, null, showId)
        }

        test("a file keeps its episode when the provider doesn't have the chosen one anymore") {
            val showId = seedShow("Dark", "wire:tv:2")
            val file = seedEpisodeFile("/tv/Dark/S01E01.mkv")
            linkTo(file, showId)

            identifyReloaded(file, "wire:tv:2", listOf("wire:tv:2-1-2", "wire:tv:2-1-9"))
                .shouldBeInstanceOf<WorkerOutcome.Failure.Problem>()
                .code shouldBe ProblemCode.NEEDS_EPISODE

            episodesOf(file) shouldBe "1x01"
        }

        test("retrying a failed file keeps all of its episodes") {
            seedSeasons()
            val file = seedEpisodeFile("/tv/Dark/Dark.S01E01-E02.mkv")
            identify(file)
            mediaLinkDao.setLifecycleState(file, LifecycleState.FAILED)

            identify(file).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value.change shouldBe null

            episodesOf(file) shouldBe "1x01 1x02"
        }

        test("jobs that wait for the metadata of a show keep the episodes of their file") {
            val payload = JobPayload.Identify(
                RemoteId.parseOrThrow("wire:tv:1"),
                EpisodeFile(airDate = LocalDate(2024, 3, 8)),
                uncertain = true,
            )
            payload.encode().decodeJobPayload<JobPayload.Identify>() shouldBe payload
            payload.episode shouldBe EpisodeFile(airDate = LocalDate(2024, 3, 8))
            JobPayload.Identify(RemoteId.parseOrThrow("wire:movie:1")).episode shouldBe null
        }

        // ---- episodes by their titles ------------------------------------------

        suspend fun setTitles(
            showId: MetadataId,
            season: Int,
            vararg titles: String,
        ) = titles.forEachIndexed { index, title ->
            db
                .update(METADATA)
                .set(METADATA.TITLE, title)
                .where(METADATA.ROOT_ID.eq(showId), METADATA.PARENT_INDEX.eq(season), METADATA.INDEX.eq(index + 1))
                .execute()
        }

        test("titles in the names of files tell episodes that have other numbers") {
            val show = seedShow("Long", "wire:tv:12", episodes = 1..6)
            setTitles(show, 1, "Romance Dawn", "The Great Swordsman", "Morgan versus Luffy", "Luffy's Past", "Fear", "Desperate Situation")
            val names = mapOf(
                "S01E01 - Romance Dawn" to "1x01",
                "S01E02 - The Great Swordsman" to "1x02",
                "S02E01 - Morgan versus Luffy" to "1x03",
                "S02E02 - Luffys Past" to "1x04",
                // Its title was translated differently.
                "S02E03 - Terrifying" to "1x05",
                "S02E04 - Desperate Situation" to "1x06",
            )
            val files = names.mapKeys { (name) -> seedEpisodeFile("/tv/Long/Season ${name[2]}/Long - $name.mkv") }
            files.forEach { (file, episode) ->
                identify(file).isUncertain() shouldBe false
                episodesOf(file) shouldBe episode
            }
        }

        test("files that got the wrong episode by their number are corrected once the titles are known, unless the user chose it") {
            val show = seedShow("Long", "wire:tv:12", episodes = 1..4)
            setTitles(show, 1, "Pilot Light", "Broken Arrow", "Silver Lining", "Golden Hour")
            val files = listOf("Broken Arrow", "Silver Lining", "Golden Hour").mapIndexed { index, title ->
                seedEpisodeFile("/tv/Long/Season 1/Long - S01E0${index + 1} - $title.mkv")
            }
            linkTo(files[0], show, episode = 1)
            linkTo(files[1], show, episode = 2)
            db
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.CHOSEN_AT, 1L)
                .where(MEDIA_LINK.ID.eq(files[1]))
                .execute()

            identify(files[2])

            episodesOf(files[2]) shouldBe "1x04"
            val corrected = SqliteJobDao(db).listByTarget(TargetKind.MEDIA_LINK.name, files[0].value).single { it.stage == Stage.IDENTIFY }
            corrected.payload.decodeJobPayload<JobPayload.Identify>()?.replaces shouldBe true
            SqliteJobDao(db).listByTarget(TargetKind.MEDIA_LINK.name, files[1].value).none { it.stage == Stage.IDENTIFY } shouldBe true
        }

        test("a show with the titles of the files is certain, whatever its name") {
            val show = seedShow("Entirely Different", "wire:tv:12")
            setTitles(show, 1, "Romance Dawn", "The Great Swordsman", "Morgan versus Luffy")
            inexactResult = "Entirely Different"
            val files = listOf("Romance Dawn", "The Great Swordsman").mapIndexed { index, title ->
                seedEpisodeFile("/tv/Long/Long - S01E0${index + 1} - $title.mkv")
            }
            identify(files[0]).isUncertain() shouldBe false
            showOf(files[0]) shouldBe show
        }

        test("a show is loaded again once for all of its files with a missing episode") {
            seedShow("Dark", "wire:tv:1")
            val match = ProviderMatch(ProviderId("wire"), RemoteId.parseOrThrow("wire:tv:1"), MediaKind.TV, "Dark")
            val (identifier, jobDao, queue) = makeIdentifier(SearchOnlyProvider(listOf(match)))
            val files = (7..9).map { seedEpisodeFile("/tv/Dark/S01E0$it.mkv") }

            suspend fun submit(file: MediaLinkId) =
                queue.submit(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, file.value, "/x/${file.value}", nextAttemptAt = 0))

            suspend fun runNext(): WorkerOutcome<JobResult>? {
                val job = queue.claimNext(Stage.IDENTIFY, "test") ?: return null
                return identifier.run(job).also { outcome ->
                    when (outcome) {
                        is WorkerOutcome.Success -> jobDao.complete(job.row.id, 1, outcome.value)
                        is WorkerOutcome.Failure -> jobDao.fail(job.row.id, "", 1, terminal = true)
                    }
                }
            }
            // It isn't loaded when its run is cancelled.
            submit(files.first())
            runNext().shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            val cancelled = queue.claimNext(Stage.REFRESH_METADATA, "test").shouldNotBeNull()
            jobDao.cancelRun(cancelled.rootJobIdForChildren, 1)
            jobDao.fail(cancelled.row.id, "", 1)

            files.take(2).forEach { submit(it) }
            repeat(2) { runNext().shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>() }
            runNext() shouldBe null
            jobDao.complete(
                queue
                    .claimNext(Stage.REFRESH_METADATA, "test")
                    .shouldNotBeNull()
                    .row.id,
                1,
            )
            db
                .update(METADATA)
                .set(METADATA.METADATA_REVISION, 1)
                .where(METADATA.REMOTE_ID.eq("wire:tv:1"))
                .execute()
            queue.claimNext(Stage.REFRESH_METADATA, "test") shouldBe null
            repeat(2) { runNext().shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().code shouldBe ProblemCode.NEEDS_EPISODE }

            submit(files.last())
            runNext().shouldBeInstanceOf<WorkerOutcome.Failure.Problem>().code shouldBe ProblemCode.NEEDS_EPISODE
            queue.claimNext(Stage.REFRESH_METADATA, "test") shouldBe null
        }

        test("the title of a file is enough in a show that the user chose, even when the files around it are from another one") {
            val chosen = seedShow("Justice League", "wire:tv:2", episodes = 1..3)
            setTitles(chosen, 1, "The Savage Time (1)", "The Savage Time (2)", "The Savage Time (3)")
            val file = seedEpisodeFile("/tv/Justice League/Season 1/Justice League - S01E25 - The Savage Time (2).mkv")
            val others = listOf(
                "Initiation",
                "Kid Stuff",
                "Hawk and Dove",
                "Fearful Symmetry",
                "The Return",
                "Ultimatum",
                "Dark Heart",
                "Wake the Dead",
                "The Balance",
                "Double Date",
                "Clash",
            )
            others.forEachIndexed { index, title ->
                val number = (index + 1).toString().padStart(2, '0')
                seedEpisodeFile("/tv/Justice League/Season 3/Justice League - S03E$number - $title.mkv")
            }
            identifyReloaded(file, chosen = "wire:tv:2").shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            episodesOf(file) shouldBe "1x02"
        }

        listOf(false, true).forEach { isChosen ->
            test("a show that contradicts the titles of its files is replaced unless the user chose it, chosen: $isChosen") {
                val series = "Battlestar Galactica"
                val wrong = seedShow(series, "wire:tv:71365", episodes = 1..2, year = 2003)
                setTitles(wrong, 1, "Night 1", "Night 2")
                val right = seedShow(series, "wire:tv:1972", episodes = 1..5, year = 2004)
                val names = listOf("33", "Water", "Bastille Day", "Act of Contrition", "You Can't Go Home Again")
                setTitles(right, 1, *names.toTypedArray())
                val files = names.mapIndexed { index, title ->
                    seedEpisodeFile("/tv/$series (2003)/Season 1/$series (2003) - S01E0${index + 1} - $title.mkv")
                }
                files.take(2).forEachIndexed { index, file -> linkTo(file, wrong, index + 1) }
                if (isChosen) {
                    db
                        .update(MEDIA_LINK)
                        .set(MEDIA_LINK.CHOSEN_AT, 1L)
                        .where(MEDIA_LINK.ID.eq(files.first()))
                        .execute()
                }
                var searchCount = 0
                val match = ProviderMatch(
                    providerId = ProviderId("wire"),
                    remoteId = RemoteId.parseOrThrow("wire:tv:1972"),
                    mediaKind = MediaKind.TV,
                    title = series,
                    year = 2004,
                    isConfirmed = true,
                )
                val (identifier, jobDao, queue) = makeIdentifier(SearchOnlyProvider(listOf(match), onSearchInvoked = { searchCount++ }))
                val root = queue.submit(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "x", "/x", nextAttemptAt = 0))
                files.drop(2).forEach { file ->
                    queue.submit(
                        testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, file.value, "/x", nextAttemptAt = 0, rootJobId = root),
                    )
                }
                while (true) {
                    val job = queue.claimNext(Stage.IDENTIFY, "test") ?: break
                    val outcome = identifier.run(job).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
                    jobDao.complete(job.row.id, 1, outcome.value)
                }

                if (isChosen) {
                    files.map { showOf(it) } shouldBe listOf(wrong, wrong, null, null, null)
                    searchCount shouldBe 0
                } else {
                    files.map { showOf(it) }.toSet() shouldBe setOf(right)
                    files.map { episodesOf(it) } shouldBe (1..5).map { "1x0$it" }
                    searchCount shouldBe 1
                }
            }
        }

        test("the files of a show ask the provider only once") {
            var searches = 0
            val provider = SearchOnlyProvider(emptyList(), onSearchInvoked = { searches++ })
            val (identifier, _, queue) = makeIdentifier(provider)
            val files = (1..3).map { seedEpisodeFile("/tv/Dark/S01E0$it.mkv") }
            val root = queue.submit(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "x", "/x", nextAttemptAt = 0))
            for (file in files) {
                queue.submit(
                    testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, file.value, "/x", nextAttemptAt = 0, rootJobId = root),
                )
                identifier.run(queue.claimNext(Stage.IDENTIFY, "test")!!)
            }
            searches shouldBe 1
        }

        // ---- rechecks ----------------------------------------------------------

        /** Runs a job with [payload] for all [files] in one run, and those that follow. Shows don't have to be loaded again. */
        suspend fun runAll(
            provider: MetadataProvider,
            files: List<MediaLinkId>,
            payload: JobPayload? = JobPayload.Recheck,
        ) {
            val (identifier, jobDao, queue) = makeIdentifier(provider)
            val root = queue.submit(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "x", "/x", nextAttemptAt = 0))
            files.forEach { file ->
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = file.value,
                        targetPath = "/x",
                        payload = payload?.encode(),
                        nextAttemptAt = 0,
                        rootJobId = root,
                    ),
                )
            }
            while (true) {
                val refresh = queue.claimNext(Stage.REFRESH_METADATA, "test")
                if (refresh != null) jobDao.complete(refresh.row.id, 1)
                val job = queue.claimNext(Stage.IDENTIFY, "test") ?: if (refresh == null) break else continue
                when (val outcome = identifier.run(job)) {
                    is WorkerOutcome.Success -> {
                        jobDao.complete(job.row.id, 1, outcome.value)
                    }

                    is WorkerOutcome.Failure -> {
                        jobDao.fail(job.row.id, "", 1, terminal = true, problem = outcome.toProblem(Stage.IDENTIFY))
                    }
                }
            }
        }

        suspend fun isUncertain(file: MediaLinkId) = mediaLinkDao.hasProblem(file, ProblemCode.UNCERTAIN_MATCH)

        fun match(
            remoteId: String,
            title: String,
            kind: MediaKind = MediaKind.TV,
            year: Int? = null,
        ) = ProviderMatch(ProviderId("wire"), RemoteId.parseOrThrow(remoteId), kind, title, year, isConfirmed = kind == MediaKind.TV)

        suspend fun markUncertain(files: List<MediaLinkId>) {
            val dao = SqliteJobDao(db)
            files.forEach { file ->
                val job = dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, file.value, "/x", nextAttemptAt = 0))
                dao.claim(Stage.IDENTIFY, "test", 0).shouldNotBeNull()
                dao.complete(job, 1, JobResult(problem = JobProblem(ProblemCode.UNCERTAIN_MATCH, "Uncertain", target = "match")))
            }
        }

        test("a recheck settles matches that the titles of the files confirm, and leaves the others alone") {
            val stargirl = seedShow("DC's Stargirl", "wire:tv:80986")
            setTitles(stargirl, 1, "Pilot", "S.T.R.I.P.E.", "Icicle")
            val certain = listOf("Pilot", "S.T.R.I.P.E", "Icicle").mapIndexed { index, title ->
                seedEpisodeFile("/tv/Stargirl/Season 1/Stargirl - S01E0${index + 1} - $title.mkv").also { linkTo(it, stargirl, index + 1) }
            }
            val other = seedShow("Night Shift", "wire:tv:2")
            setTitles(other, 1, "Alpha", "Beta", "Gamma")
            val open = listOf("Storm", "River", "Castle").mapIndexed { index, title ->
                seedEpisodeFile("/tv/Shift/Season 1/Shift - S01E0${index + 1} - $title.mkv").also { linkTo(it, other, index + 1) }
            }
            markUncertain(certain + open)

            runAll(SearchOnlyProvider(emptyList()), certain + open)

            certain.map { isUncertain(it) } shouldBe listOf(false, false, false)
            certain.map { episodesOf(it) } shouldBe listOf("1x01", "1x02", "1x03")
            open.map { isUncertain(it) } shouldBe listOf(true, true, true)
            open.map { showOf(it) }.toSet() shouldBe setOf(other)
        }

        test("a movie is rechecked, but not replaced by one that fits less") {
            val now = Clock.System.now()

            suspend fun movie(
                title: String,
                year: Int,
                remoteId: String,
            ) = metadataDao.insertMetadata(
                Metadata(
                    id = MetadataId(ObjectId.next()),
                    remoteId = remoteId,
                    title = title,
                    firstAvailableAt = Instant.parse("$year-06-01T00:00:00Z"),
                    mediaKind = MediaKind.MOVIE,
                    mediaType = MediaType.MOVIE,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            val (link) = seedScannedMovie()
            val current = movie("My Movie", 2020, "wire:movie:1")
            movie("Another Movie", 1950, "wire:movie:2")
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, current, current))
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.READY)
            markUncertain(listOf(link.id))
            val provider = SearchOnlyProvider(listOf(match("wire:movie:2", "Another Movie", MediaKind.MOVIE, 1950)))
            runAll(provider, listOf(link.id))
            mediaLinkDao.findById(link.id)!!.metadataId shouldBe current
            isUncertain(link.id) shouldBe false
        }

        listOf(true, false).forEach { isLinked ->
            test("a season that the provider has as a show of its own is linked to that one, when linked before: $isLinked") {
                val show = seedShow("Justice League", "wire:tv:1618", episodes = 1..3)
                setTitles(show, 1, "Secret Origins (1)", "In Blackest Night (1)", "The Enemy Below (1)")
                (1..3).forEach { addEpisode(show, season = 3, it) }
                val unlimited = seedShow("Justice League Unlimited", "wire:tv:84200", episodes = 1..6)
                val titles = listOf("Initiation", "Kid Stuff", "Hawk and Dove", "Fearful Symmetry", "Wake the Dead", "Dark Heart")
                setTitles(unlimited, 1, *titles.toTypedArray())
                setTitles(show, 3, "Alpha", "Beta", "Gamma")
                val first = listOf("Secret Origins (1)", "In Blackest Night (1)", "The Enemy Below (1)").mapIndexed { index, title ->
                    seedEpisodeFile("/tv/Justice League/Season 1/Justice League - S01E0${index + 1} - $title.mkv")
                        .also { linkTo(it, show, index + 1) }
                }
                val third = titles.mapIndexed { index, title ->
                    seedEpisodeFile("/tv/Justice League/Season 3/Justice League - S03E0${index + 1} - $title.mkv")
                }
                if (isLinked) {
                    third.take(3).forEachIndexed { index, file -> linkTo(file, show, index + 1) }
                    markUncertain(third.take(3))
                }
                val queries = mutableListOf<ProviderQuery>()
                val provider = object : MetadataProvider by SearchOnlyProvider(emptyList()) {
                    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
                        queries += query
                        val isRelated = query.relatedTo?.canonical == "wire:tv:1618"
                        val found = if (isRelated) {
                            match("wire:tv:84200", "Justice League Unlimited")
                        } else {
                            match("wire:tv:1618", "Justice League")
                        }
                        return WorkerOutcome.Success(listOf(found))
                    }
                }

                runAll(provider, third)

                first.map { showOf(it) }.toSet() shouldBe setOf(show)
                third.map { showOf(it) }.toSet() shouldBe setOf(unlimited)
                third.map { episodesOf(it) } shouldBe (1..6).map { "1x0$it" }
                third.map { isUncertain(it) }.toSet() shouldBe setOf(false)
                val related = queries.single { it.relatedTo != null }
                related.episodes.map { it.title } shouldBe titles
            }
        }

        test("episodes that the provider doesn't have get the title of the file until it knows them") {
            val show = seedShow("Samurai Jack", "wire:tv:2723")
            val user = TestLibrary(db).addUser("user")
            val certain = seedEpisodeFile("/tv/Samurai Jack/Season 1/Samurai Jack - S01E01.mkv").also { linkTo(it, show) }
            val file = seedEpisodeFile("/tv/Samurai Jack/Season 4/Samurai Jack - S04E12 - Jack and the Gangsters.mkv")
            val copy = seedEpisodeFile("/tv/Samurai Jack/Season 4/Samurai Jack - S04E12 - Jack and the Gangsters 720p.mkv")
            val untitled = seedEpisodeFile("/tv/Samurai Jack/Season 4/Samurai Jack - S04E13.mkv")
            runAll(SearchOnlyProvider(emptyList()), listOf(file, copy, untitled), payload = null)

            showOf(file) shouldBe show
            ProblemCode.entries.filter { mediaLinkDao.hasProblem(file, it) } shouldBe emptyList()
            val episode = metadataDao.find(mediaLinkDao.findById(file)!!.metadataId!!)!!
            episode.title shouldBe "Jack and the Gangsters"
            episodesOf(file) shouldBe "4x12"
            mediaLinkDao.findById(copy)!!.metadataId shouldBe episode.id
            metadataDao.find(episode.parentId!!)!!.run { title to index } shouldBe ("Season 4" to 4)
            mediaLinkDao.findById(untitled)!!.metadataId shouldBe null
            mediaLinkDao.findFilesWithOwnEpisode(show).map { it.id }.toSet() shouldBe setOf(file, copy)

            db.execute("INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES (?, ?, 5)", user.value, episode.id.value)
            // It has another number there.
            addEpisode(show, season = 1, 7)
            db
                .update(METADATA)
                .set(METADATA.TITLE, "Jack and the Gangsters")
                .where(METADATA.REMOTE_ID.eq("${show.value}-1-7"))
                .execute()
            runAll(SearchOnlyProvider(emptyList()), listOf(file, copy))
            episodesOf(file) shouldBe "1x07"
            episodesOf(copy) shouldBe "1x07"
            metadataDao.find(episode.id) shouldBe null
            metadataDao.find(episode.parentId!!) shouldBe null
            db.fetchCount(WATCHED_MEDIA, WATCHED_MEDIA.METADATA_ID.eq(mediaLinkDao.findById(file)!!.metadataId)) shouldBe 1
            episodesOf(certain) shouldBe "1x01"
        }

        test("all episodes of a file stay watched when the provider knows them") {
            val show = seedShow("Dark", "wire:tv:1")
            val user = TestLibrary(db).addUser("user")
            seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E01.mkv").also { linkTo(it, show) }
            val file = seedEpisodeFile("/tv/Dark/Season 10/Dark - S10E01-E02 - The Trial.mkv")
            runAll(SearchOnlyProvider(emptyList()), listOf(file), payload = null)
            episodesOf(file) shouldBe "10x01 10x02"
            val own = listOfNotNull(mediaLinkDao.findById(file)!!.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(file)
            own.forEach {
                db.execute(
                    "INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES (?, ?, 5)",
                    user.value,
                    it.value,
                )
            }

            (1..2).forEach { addEpisode(show, season = 10, it) }
            setTitles(show, 10, "Judgement Day", "Aftermath")
            val payload = JobPayload.Identify(RemoteId.parseOrThrow("wire:tv:1"), 10, 1, lastEpisodeNumber = 2, replaces = true)
            runAll(SearchOnlyProvider(emptyList()), listOf(file), payload)
            episodesOf(file) shouldBe "10x01 10x02"
            val episodes = listOfNotNull(mediaLinkDao.findById(file)!!.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(file)
            episodes.intersect(own.toSet()) shouldBe emptySet()
            db.fetchCount(WATCHED_MEDIA, WATCHED_MEDIA.METADATA_ID.`in`(episodes)) shouldBe 2
        }

        test("all files of a show move to another one with what was watched, and those of the shows next to it stay") {
            val wrong = seedShow("Dark", "wire:tv:1")
            val right = seedShow("Dark", "wire:tv:2", episodes = 1..2)
            val neighbor = seedShow("Ozark", "wire:tv:3")
            val user = TestLibrary(db).addUser("user")
            val first = seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E01.mkv").also { linkTo(it, wrong) }
            val version = seedEpisodeFile("/tv/Dark (2017)/Season 1/Dark - S01E01.mkv").also { linkTo(it, wrong) }
            // The user chose another episode for it than its name tells.
            val chosen = seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E02.mkv")
            identify(chosen, chosen = "wire:tv:1", episodes = listOf("wire:tv:1-1-3"))
            val missing = seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E03.mkv").also { linkTo(it, wrong, episode = 2) }
            val withoutEpisode = seedEpisodeFile("/tv/Dark/Season 2/Dark - S02E01.mkv")
            val ofNeighbor = seedEpisodeFile("/tv/Ozark/Season 1/Ozark - S01E01.mkv").also { linkTo(it, neighbor) }
            val openOfNeighbor = seedEpisodeFile("/tv/Ozark/Season 1/Ozark - S01E09.mkv")
            val flat = seedEpisodeFile("/tv/Ozark/Ozark - S01E08.mkv")
            identifyReloaded(withoutEpisode, chosen = "wire:tv:1")
            identifyReloaded(openOfNeighbor, chosen = "wire:tv:3")
            identifyReloaded(flat, chosen = "wire:tv:3")

            suspend fun watch(file: MediaLinkId) {
                val episode = mediaLinkDao.findById(file)!!.metadataId!!.value
                db.execute(
                    "INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES (?, ?, '2026-01-01T00:00:00.000000000Z')",
                    user.value,
                    episode,
                )
            }
            watch(first)
            watch(chosen)

            val matcher = ShowMatcher(mediaLinkDao, libraryDao, SqliteJobDao(db))
            matcher.match(metadataDao.find(wrong)!!, RemoteId.parseOrThrow("wire:tv:2"), userId = null) shouldBe ProblemGroupResult(5)
            runAll(SearchOnlyProvider(emptyList()), emptyList())

            listOf(first, version, chosen, missing, withoutEpisode).map { showOf(it) } shouldBe List(5) { right }
            listOf(first, version, chosen).map { episodesOf(it) } shouldBe listOf("1x01", "1x01", "1x02")
            listOf(missing, withoutEpisode).map { mediaLinkDao.findById(it)!!.metadataId } shouldBe listOf(null, null)
            listOf(ofNeighbor, openOfNeighbor, flat).map { showOf(it) } shouldBe List(3) { neighbor }
            val episodes = listOf(first, chosen).map { mediaLinkDao.findById(it)!!.metadataId }
            db.fetchCount(WATCHED_MEDIA, WATCHED_MEDIA.METADATA_ID.`in`(episodes)) shouldBe 2

            matcher.match(metadataDao.find(wrong)!!, RemoteId.parseOrThrow("wire:tv:2"), userId = null) shouldBe ProblemGroupResult(0)
        }

        suspend fun MediaLinkId.episodeId() = mediaLinkDao.findById(this)!!.metadataId

        suspend fun watch(file: MediaLinkId) {
            val user = TestLibrary(db).addUser("user-${file.value}")
            val episode = file.episodeId()!!.value
            db.execute(
                "INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES (?, ?, '2026-01-01T00:00:00.000000000Z')",
                user.value,
                episode,
            )
        }

        fun watchedCount(episodeId: MetadataId?) = db.fetchCount(WATCHED_MEDIA, WATCHED_MEDIA.METADATA_ID.eq(episodeId))

        suspend fun matchShow(
            showId: MetadataId,
            remoteId: String,
        ) {
            ShowMatcher(mediaLinkDao, libraryDao, SqliteJobDao(db))
                .match(metadataDao.find(showId)!!, RemoteId.parseOrThrow(remoteId), userId = null)
            runAll(SearchOnlyProvider(emptyList()), emptyList())
        }

        test("what was watched stays with files whose episode the chosen show doesn't have, until they have one") {
            val wrong = seedShow("Dark", "wire:tv:1", episodes = 1..4)
            val other = seedShow("Dark", "wire:tv:2", episodes = 1..2)
            val right = seedShow("Dark", "wire:tv:3", episodes = 1..4)
            val file = seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E04.mkv").also { linkTo(it, wrong, episode = 4) }
            watch(file)
            matchShow(wrong, "wire:tv:2")
            file.episodeId() shouldBe null
            matchShow(other, "wire:tv:3")
            showOf(file) shouldBe right
            watchedCount(file.episodeId()) shouldBe 1
            db.fetchCount(KEPT_WATCHED) shouldBe 0
        }

        test("episodes that only the names of files tell stay watched when their show is matched again") {
            val show = seedShow("Dark", "wire:tv:1")
            val other = seedShow("Dark", "wire:tv:2")
            val files = listOf("S01E08 - The Cave", "S01E09 - The Lake").map { seedEpisodeFile("/tv/Dark/Season 1/Dark - $it.mkv") }
            files.forEach { identifyReloaded(it, chosen = "wire:tv:1") }
            files.map { metadataDao.find(it.episodeId()!!)!!.isFromFile } shouldBe listOf(true, true)
            files.forEach { watch(it) }

            matchShow(show, "wire:tv:1")
            files.map { showOf(it) to watchedCount(it.episodeId()) } shouldBe List(2) { show to 1 }

            // One of them is known there.
            addEpisode(other, season = 1, 9)
            matchShow(show, "wire:tv:2")
            files.map { showOf(it) to watchedCount(it.episodeId()) } shouldBe List(2) { other to 1 }
            files.map { metadataDao.find(it.episodeId()!!)!!.isFromFile } shouldBe listOf(true, false)

            // The user chose their show, but not that nobody knows them.
            addEpisode(other, season = 1, 8)
            runAll(SearchOnlyProvider(emptyList()), files)
            metadataDao.find(files.first().episodeId()!!)!!.isFromFile shouldBe false
            files.map { showOf(it) to watchedCount(it.episodeId()) } shouldBe List(2) { other to 1 }
        }

        test("only the episodes that were watched stay watched, also when copies of a file become one") {
            val wrong = seedShow("Dark", "wire:tv:1")
            val short = seedShow("Dark", "wire:tv:2", episodes = 1..1)
            seedShow("Dark", "wire:tv:3")
            val files = listOf("Dark", "Dark (2017)").map { seedEpisodeFile("/tv/$it/Season 1/Dark - S01E02E03.mkv") }
            val episodes = metadataDao.findAllByRootIdAndType(wrong, MediaType.TV_EPISODE).sortedBy { it.index }.map { it.id }
            files.forEach { mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(it, episodes[1], wrong, listOf(episodes[2]))) }
            watch(files.first())
            matchShow(wrong, "wire:tv:2")
            files.map { it.episodeId() } shouldBe listOf(null, null)
            mediaLinkDao.mergeInto(files.first(), files.last(), RenamedTitle.KEEP) shouldBe true
            matchShow(short, "wire:tv:3")
            val linked = listOfNotNull(files.last().episodeId()) + mediaLinkDao.findAdditionalEpisodeIds(files.last())
            linked.map { watchedCount(it) } shouldBe listOf(1, 0)
        }

        test("a chosen show stays when the match was interrupted, and a number that was chosen with it too") {
            seedShow("Dark", "wire:tv:1").also { addEpisode(it, season = 1, 9) }
            val show = seedShow("Dark", "wire:tv:2")
            val file = seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E09.mkv")
            identify(file, chosen = "wire:tv:2")
            db.execute("DELETE FROM job")
            db.execute("DELETE FROM media_link_problem")
            addEpisode(show, season = 1, 9)
            identify(file)
            mediaLinkDao.findById(file)!!.run { listOf(rootMetadataId, chosenAt != null, isNumberFromName) } shouldBe
                listOf(show, true, true)

            val other = seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E08.mkv")
            identifyReloaded(other, chosen = "wire:tv:2-1-8")
            other.episodeId() shouldBe null
            addEpisode(show, season = 1, 8)
            identifyReloaded(other)
            episodesOf(other) shouldBe "1x08"
            mediaLinkDao.findById(other)!!.isEpisodeChosen shouldBe true
        }

        test("a single file doesn't take what was watched of the other show with it") {
            val wrong = seedShow("Frasier", "wire:tv:1")
            seedShow("Frasier", "wire:tv:2")
            val old = seedEpisodeFile("/tv/Frasier (1993)/Season 1/Frasier - S01E01.mkv").also { linkTo(it, wrong) }
            val new = seedEpisodeFile("/tv/Frasier (2023)/Season 1/Frasier - S01E01.mkv").also { linkTo(it, wrong) }
            watch(old)
            identify(new, chosen = "wire:tv:2")
            watchedCount(new.episodeId()) shouldBe 0
            watchedCount(old.episodeId()) shouldBe 1
        }

        test("renamed files belong to the show that they were identified as") {
            val dark = seedShow("Dark", "wire:tv:1")
            val ozark = seedShow("Ozark", "wire:tv:2")
            val file = seedEpisodeFile("/tv/Ozark/Season 1/Ozark - S01E09.mkv")
            identifyReloaded(file, chosen = "wire:tv:2")
            // It keeps the episode of its old name.
            linkTo(file, dark)
            db.execute("UPDATE media_link SET renamed_at = 5")
            mediaLinkDao.findFilesOfShow(dark).shouldBeEmpty()
            mediaLinkDao.findFilesOfShow(ozark).map { it.id } shouldBe listOf(file)
        }

        test("a title that couldn't be loaded before is loaded when the match is tried again") {
            val old = seedShow("Dark", "wire:tv:1")
            val file = seedEpisodeFile("/tv/Dark/Season 1/Dark - S01E02.mkv").also { linkTo(it, old, 2) }
            val (identifier, jobDao, queue) = makeIdentifier(SearchOnlyProvider(emptyList()))
            val path = mediaLinkDao.findById(file)!!.filePath
            val payload = JobPayload.Identify(RemoteId.parseOrThrow("wire:tv:2"), 1, 2, filePath = path, replaces = true).encode()
            queue.submit(
                testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, file.value, "/x", nextAttemptAt = 0, payload = payload),
            )
            val retry = queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull()
            jobDao.complete(retry.row.id, 1, identifier.run(retry).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>().value)
            val refresh = queue.claimNext(Stage.REFRESH_METADATA, "test").shouldNotBeNull()
            refresh.row.targetId shouldBe "wire:tv:2"

            val show = seedShow("Dark", "wire:tv:2")
            jobDao.complete(refresh.row.id, 1)
            val held = queue.claimNext(Stage.IDENTIFY, "test").shouldNotBeNull()
            held.row.payload shouldBe payload
            identifier.run(held).shouldBeInstanceOf<WorkerOutcome.Success<JobResult>>()
            showOf(file) shouldBe show
            episodesOf(file) shouldBe "1x02"
        }

        test("openings that were seen as unknown episodes become extras") {
            val show = seedShow("Dark", "wire:tv:1")
            seedEpisodeFile("/tv/Dark/Dark - S01E01.mkv").also { linkTo(it, show) }
            val opening = seedEpisodeFile("/tv/Dark/Dark - Opening Theme.mkv")
            runAll(SearchOnlyProvider(emptyList()), listOf(opening), payload = null)
            mediaLinkDao.findById(opening)!!.run { extraType to rootMetadataId } shouldBe ("OTHER" to show)
        }
    })
