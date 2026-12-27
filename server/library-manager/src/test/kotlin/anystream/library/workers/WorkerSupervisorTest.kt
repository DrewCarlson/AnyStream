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

import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.CommandCoordinator
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.media.analyzer.MediaFileAnalyzer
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
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import org.jooq.DSLContext
import java.nio.file.FileSystems
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * End-to-end pipeline run: a single DISCOVER job seeds a single video file,
 * which fans out into IDENTIFY → ANALYZE → ENRICH and produces an
 * `Enriched` lifecycle event.
 *
 * We drive each stage through [WorkerLoop.executeOne] sequentially rather
 * than running the full polling supervisor: the test database is a single
 * SQLite connection (see `bindTestDatabase`), and concurrent transactions
 * across worker pools race the underlying JDBC driver. Production uses WAL
 * mode + a connection pool. The pipeline wiring being verified here
 * (which stage enqueues which next stage, and which lifecycle event lands)
 * is unaffected by that test simplification.
 */
class WorkerSupervisorTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val fs = FileSystems.getDefault()
        // The analyzer only reads files that exist on the disk.
        val moviesRoot by bindForTest({ createTempDirectory("movies-") }, { it.deleteRecursively() })

        test("each setting of the workers has an effect") {
            val supervisor = WorkerSupervisor(mockk(), mockk(), emptySet(), db, mockk(), mockk())
            supervisor.readPoolSizes() shouldBe mapOf(
                Stage.DISCOVER to 1,
                Stage.IDENTIFY to 4,
                Stage.ANALYZE to 1,
                Stage.ENRICH to 1,
                Stage.REFRESH_METADATA to 2,
                Stage.FETCH_IMAGE to 4,
            )
            listOf("discover", "identify", "analyze", "enrich", "images").forEachIndexed { index, name ->
                db.execute("UPDATE setting SET value = ? WHERE key = ?", "${index + 5}", "workers.$name") shouldBe 1
            }
            supervisor.readPoolSizes() shouldBe mapOf(
                Stage.DISCOVER to 5,
                Stage.IDENTIFY to 6,
                Stage.ANALYZE to 7,
                Stage.ENRICH to 8,
                Stage.REFRESH_METADATA to 2,
                Stage.FETCH_IMAGE to 9,
            )
        }

        test("DISCOVER fans out through identify/analyze/enrich and emits Enriched")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val movieDir = moviesRoot.resolve("Test (2020)").createDirectory()
                libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
                val rootDir = libraryDao.fetchDirectoryByPath(moviesRoot.absolutePathString())!!

                val metadataDao = MetadataDao(db)
                val mediaChangeNotifier = testMediaChangeNotifier()
                val scanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, mediaChangeNotifier)
                val analyzerImpl = MediaFileAnalyzer({ mockk(relaxed = true) }, mediaLinkDao)
                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val publisher = LifecyclePublisher()

                // Pre-seed metadata so the identifier finds the row by remote_id
                // and skips the REFRESH_METADATA path. `id` is opaque (ObjectId);
                // `remote_id` carries the provider-scoped form the search will
                // use to locate the row.
                val remoteId = RemoteId.parseOrThrow("wire:movie:1")
                val metadataId = MetadataId(anystream.util.ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = metadataId,
                        remoteId = remoteId.canonical,
                        title = "T",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )

                val provider = object : MetadataProvider {
                    override val id: ProviderId = ProviderId("wire")
                    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE)

                    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
                        WorkerOutcome.Success(
                            listOf(
                                ProviderMatch(
                                    providerId = id,
                                    remoteId = remoteId,
                                    mediaKind = MediaKind.MOVIE,
                                    title = "T",
                                    year = 2020,
                                ),
                            ),
                        )

                    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
                        WorkerOutcome.Failure.ProviderFailure(providerId = "wire")

                    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> =
                        WorkerOutcome.Failure.IoFailure()
                }
                val core =
                    CoreMetadataService(ProviderChain(setOf(provider)), MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
                val resolver = PolicyResolver(jobDao, SqliteCommandPolicyDao(db))
                val coordinator = CommandCoordinator(jobDao, resolver, stubJobScopeResolver())

                val realVideo = movieDir.resolve("Test (2020).mp4").createFile()

                val discoverer = Discoverer(
                    scanner,
                    libraryDao,
                    mediaLinkDao,
                    queue,
                    publisher,
                    fs,
                    mockk(relaxed = true),
                    testLocalArtwork(db, fs),
                    mockk(),
                    testNfoFiles(db, fs),
                    mockk(),
                )
                val identifier = Identifier(
                    mediaLinkDao = mediaLinkDao,
                    libraryDao = libraryDao,
                    metadataDao = metadataDao,
                    showOrderDao = ShowOrderDao(db),
                    queue = queue,
                    coordinator = coordinator,
                    core = core,
                    fs = fs,
                    lifecycle = publisher,
                    music = mockk(),
                    audiobooks = mockk(),
                    books = mockk(),
                    scanner = scanner,
                )
                val analyzer = Analyzer(analyzerImpl, mediaLinkDao, queue, publisher)
                val enricher = Enricher(
                    mediaLinkDao,
                    libraryDao,
                    queue,
                    publisher,
                    mediaChangeNotifier,
                    testLocalArtwork(db, fs),
                    testNfoFiles(db, fs),
                )
                val loops = mapOf(
                    Stage.DISCOVER to WorkerLoop(discoverer, queue),
                    Stage.IDENTIFY to WorkerLoop(identifier, queue),
                    Stage.ANALYZE to WorkerLoop(analyzer, queue),
                    Stage.ENRICH to WorkerLoop(enricher, queue),
                )

                // Drain one job at a time across the four stages. The queue
                // hands us jobs in submission order per stage so the pipeline
                // unfolds naturally: DISCOVER → IDENTIFY → ANALYZE → ENRICH.
                queue.submit(
                    testNewJobRow(
                        stage = Stage.DISCOVER,
                        targetKind = TargetKind.DIRECTORY,
                        targetId = rootDir.id.value,
                        targetPath = "/${library.id.value}/${rootDir.id.value}",
                        nextAttemptAt = 0,
                    ),
                )

                coroutineScope {
                    val ready = CompletableDeferred<Unit>()
                    val collector = async {
                        publisher.events
                            .onSubscription { ready.complete(Unit) }
                            .first { it is LifecycleEvent.Enriched }
                    }
                    ready.await()

                    // Pump stages in pipeline order until everything is drained.
                    val stageOrder = listOf(Stage.DISCOVER, Stage.IDENTIFY, Stage.ANALYZE, Stage.ENRICH)
                    var emptyPasses = 0
                    while (emptyPasses < 2) {
                        var didWork = false
                        for (stage in stageOrder) {
                            val claimed = queue.claimNext(stage, "test-$stage") ?: continue
                            loops[stage]!!.executeOne(claimed)
                            didWork = true
                        }
                        if (didWork) emptyPasses = 0 else emptyPasses++
                    }

                    val event = collector.await()
                    event.shouldBeInstanceOf<LifecycleEvent.Enriched>()
                }

                // Final sanity check: the video link reached READY.
                val finalLink = mediaLinkDao.findByFilePath(realVideo.absolutePathString())!!
                mediaLinkDao.getLifecycleState(finalLink.id) shouldBe LifecycleState.READY
            }
    })
