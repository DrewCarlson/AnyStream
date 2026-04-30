package anystream.library.workers

import anystream.commands.LifecycleEvent
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.media.analyzer.MediaFileAnalyzer
import anystream.media.file.FileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.processor.MediaFileProcessor
import anystream.media.scanner.MediaFileScanner
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Stage
import anystream.models.api.MediaLinkMatchResult
import anystream.models.api.MetadataMatch
import anystream.util.ObjectId
import kotlin.time.Duration
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import org.jooq.DSLContext
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Clock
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
class WorkerSupervisorTest : FunSpec({

    val db: DSLContext by bindTestDatabase()
    val libraryDao by bindForTest({ LibraryDao(db) })
    val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
    val fs by bindFileSystem()

    test("DISCOVER fans out through identify/analyze/enrich and emits Enriched")
        .config(timeout = Duration.parse("10s")) {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val moviesRoot = fs.getPath("/movies").createDirectory()
            val movieDir = moviesRoot.resolve("Test (2020)").createDirectory()
            // Non-video extension keeps MediaFileAnalyzer's FFprobe path off.
            movieDir.resolve("Test (2020).placeholder").createFile()
            libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
            val rootDir = libraryDao.fetchDirectoryByPath(moviesRoot.absolutePathString())!!

            val scanner = MediaFileScanner(mediaLinkDao, libraryDao, fs)
            val analyzerImpl = MediaFileAnalyzer({ error("ffprobe not used") }, mediaLinkDao)
            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val publisher = LifecyclePublisher()

            // Real metadata row satisfies media_link.metadata_id FK.
            val metadataDao = MetadataDao(db)
            val metadataId = MetadataId(ObjectId.next())
            val now = Clock.System.now()
            metadataDao.insertMetadata(
                Metadata(
                    id = metadataId,
                    title = "T",
                    mediaKind = MediaKind.MOVIE,
                    mediaType = MediaType.MOVIE,
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            val processor: MediaFileProcessor = object : MediaFileProcessor {
                override val mediaKinds: List<MediaKind> = listOf(MediaKind.MOVIE)
                override val fileNameParser: FileNameParser = object : FileNameParser {
                    override fun parseFileName(path: Path) = ParsedFileNameResult.Unknown
                }

                override suspend fun findMetadataMatches(directory: Directory, import: Boolean) =
                    emptyList<MediaLinkMatchResult>()

                override suspend fun findMetadataMatches(mediaLink: MediaLink, import: Boolean): MediaLinkMatchResult {
                    if (mediaLink.descriptor != Descriptor.VIDEO) {
                        return MediaLinkMatchResult.NoSupportedFiles(mediaLink, null)
                    }
                    mediaLinkDao.updateMetadataIds(
                        MediaLinkMetadataUpdate(
                            mediaLinkId = mediaLink.id,
                            metadataId = metadataId,
                            rootMetadataId = metadataId,
                        ),
                    )
                    return MediaLinkMatchResult.Success(
                        mediaLink = mediaLink,
                        directory = null,
                        matches = listOf(
                            MetadataMatch.MovieMatch(
                                movie = Movie(
                                    id = metadataId,
                                    title = "T",
                                    overview = "",
                                    tmdbId = 1,
                                    imdbId = null,
                                    runtime = 1.minutes,
                                    releaseDate = now,
                                    createdAt = now,
                                    contentRating = null,
                                ),
                                remoteMetadataId = "tmdb:1",
                                remoteId = "wire:MOVIE:1",
                                exists = true,
                                providerId = "wire",
                            ),
                        ),
                        subResults = emptyList(),
                    )
                }

                override suspend fun importMetadataMatch(mediaLink: MediaLink, metadataMatch: MetadataMatch) = metadataMatch
                override suspend fun findMetadata(mediaLink: MediaLink, remoteId: String): MetadataMatch? = null
            }

            // Mark VIDEO so scanner discovers it. The scanner only recognises
            // canonical extensions, so we lay a real .mp4 alongside.
            val realVideo = movieDir.resolve("Test (2020).mp4").createFile()

            val discoverer = Discoverer(scanner, libraryDao, mediaLinkDao, queue, publisher)
            val identifier = Identifier(mediaLinkDao, libraryDao, setOf(processor), queue, publisher)
            val analyzer = Analyzer(analyzerImpl, mediaLinkDao, queue, publisher)
            val enricher = Enricher(mediaLinkDao, queue, publisher)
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
                NewJobRow(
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
