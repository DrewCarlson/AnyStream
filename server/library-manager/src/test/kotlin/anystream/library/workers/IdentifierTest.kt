package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.media.file.FileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.processor.MediaFileProcessor
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Stage
import anystream.models.api.MediaLinkMatchResult
import anystream.models.api.MetadataMatch
import anystream.util.ObjectId
import kotlin.time.Duration
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class IdentifierTest : FunSpec({

    val db: DSLContext by bindTestDatabase()
    val libraryDao by bindForTest({ LibraryDao(db) })
    val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
    val fs by bindFileSystem()

    fun fakeProcessor(
        kinds: List<MediaKind>,
        result: suspend (MediaLink, Boolean) -> MediaLinkMatchResult,
    ): MediaFileProcessor = object : MediaFileProcessor {
        override val mediaKinds: List<MediaKind> = kinds
        override val fileNameParser: FileNameParser = object : FileNameParser {
            override fun parseFileName(path: Path): ParsedFileNameResult = ParsedFileNameResult.Unknown
        }

        override suspend fun findMetadataMatches(directory: Directory, import: Boolean) = emptyList<MediaLinkMatchResult>()
        override suspend fun findMetadataMatches(mediaLink: MediaLink, import: Boolean) = result(mediaLink, import)
        override suspend fun importMetadataMatch(mediaLink: MediaLink, metadataMatch: MetadataMatch) = metadataMatch
        override suspend fun findMetadata(mediaLink: MediaLink, remoteId: String) = null
    }

    suspend fun seedScannedLink(): MediaLink {
        libraryDao.insertDefaultLibraries().shouldBeTrue()
        val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
        val moviesRoot = fs.getPath("/movies").createDirectory()
        val movieDir = moviesRoot.resolve("My Movie (2020)").createDirectory()
        val moviePath = movieDir.resolve("My Movie.mp4").createFile()
        libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
        val parentDir = libraryDao.insertDirectory(
            parentId = libraryDao.fetchDirectoryByPath(moviesRoot.absolutePathString())!!.id,
            libraryId = library.id,
            path = movieDir.absolutePathString(),
        )
        val link = moviePath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, parentDir.id)
        mediaLinkDao.insertLink(link).shouldBeTrue()
        mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
        return link
    }

    fun makeMovie(id: MetadataId): Movie {
        val now = Clock.System.now()
        return Movie(
            id = id,
            title = "Test Movie",
            overview = "ov",
            tmdbId = 1,
            imdbId = null,
            runtime = 90.minutes,
            releaseDate = now,
            createdAt = now,
            contentRating = null,
        )
    }

    test("MEDIA_LINK target with successful match advances to MATCHED and queues ANALYZE")
        .config(timeout = Duration.parse("10s")) {
            val link = seedScannedLink()

            val metadataId = MetadataId(ObjectId.next())
            val processor = fakeProcessor(listOf(MediaKind.MOVIE)) { mediaLink, _ ->
                MediaLinkMatchResult.Success(
                    mediaLink = mediaLink,
                    directory = null,
                    matches = listOf(
                        MetadataMatch.MovieMatch(
                            movie = makeMovie(metadataId),
                            remoteMetadataId = "tmdb:1",
                            remoteId = "wire:MOVIE:1",
                            exists = true,
                            providerId = "wire",
                        ),
                    ),
                    subResults = emptyList(),
                )
            }

            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val publisher = LifecyclePublisher()
            val identifier = Identifier(mediaLinkDao, libraryDao, setOf(processor), queue, publisher)

            queue.submit(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/x/${link.id.value}",
                    nextAttemptAt = 0,
                ),
            )
            val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!

            val outcome = identifier.run(claimed)
            outcome.shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

            mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.MATCHED

            val analyzeJobs = jobDao.listByTarget(TargetKind.MEDIA_LINK.name, link.id.value)
                .filter { it.stage == Stage.ANALYZE }
            analyzeJobs.shouldHaveSize(1)
        }

    test("MEDIA_LINK target without processor returns UnsupportedMediaKind and marks FAILED")
        .config(timeout = Duration.parse("10s")) {
            val link = seedScannedLink()

            val jobDao = SqliteJobDao(db)
            val queue = SqliteJobQueue(jobDao)
            val publisher = LifecyclePublisher()
            // No processor for MOVIE kind
            val identifier = Identifier(mediaLinkDao, libraryDao, emptySet(), queue, publisher)

            queue.submit(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/x/${link.id.value}",
                    nextAttemptAt = 0,
                ),
            )
            val claimed = queue.claimNext(Stage.IDENTIFY, "test")!!

            val outcome = identifier.run(claimed)
            outcome shouldBe WorkerOutcome.Failure.UnsupportedMediaKind

            mediaLinkDao.getLifecycleState(link.id) shouldBe LifecycleState.FAILED
        }
})
