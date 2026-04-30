package anystream.library.workers

import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobQueue
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.media.processor.MediaFileProcessor
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.Stage
import anystream.models.api.MediaLinkMatchResult
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import org.slf4j.LoggerFactory

/**
 * `IDENTIFY` stage worker. Resolves provider matches for a single
 * [MediaLink] (or fans out per-link jobs for a [Directory] target). On
 * success the link is bound to its `metadataId` and lifecycle state moves
 * to [LifecycleState.MATCHED]; an `ANALYZE` job is then enqueued.
 *
 * Plan §2.1: directory targets fan out via the queue, never resolve in
 * one shot.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class Identifier(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val processors: Set<MediaFileProcessor>,
    private val queue: JobQueue,
    private val lifecycle: LifecyclePublisher,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.IDENTIFY
    override val workerId: String = "identifier-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<Unit> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        return try {
            when (job.row.targetKind) {
                TargetKind.MEDIA_LINK -> identifyMediaLink(MediaLinkId(job.row.targetId))
                TargetKind.DIRECTORY -> fanOutDirectory(DirectoryId(job.row.targetId))
                else -> WorkerOutcome.Failure.UnsupportedMediaKind
            }
        } catch (t: Throwable) {
            logger.error("Identifier failed on ${job.row.targetKind}/${job.row.targetId}", t)
            WorkerOutcome.Failure.IoFailure(cause = t, message = t.message)
        }
    }

    private suspend fun identifyMediaLink(mediaLinkId: MediaLinkId): WorkerOutcome<Unit> {
        val link = mediaLinkDao.findById(mediaLinkId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget

        // Subtitle / image siblings are paired by the Enricher, not identified.
        if (link.descriptor != Descriptor.VIDEO && link.descriptor != Descriptor.AUDIO) {
            return WorkerOutcome.Success(Unit)
        }

        val processor = processors.firstOrNull { it.mediaKinds.contains(link.mediaKind) }
        if (processor == null) {
            mediaLinkDao.setLifecycleState(
                mediaLinkId = mediaLinkId,
                state = LifecycleState.FAILED,
                error = "no processor for ${link.mediaKind}",
            )
            lifecycle.emit(
                LifecycleEvent.IdentifyFailed(
                    mediaLinkId = mediaLinkId,
                    failure = WorkerOutcome.Failure.UnsupportedMediaKind,
                ),
            )
            return WorkerOutcome.Failure.UnsupportedMediaKind
        }

        val result = try {
            processor.findMetadataMatches(link, import = true)
        } catch (t: Throwable) {
            mediaLinkDao.setLifecycleState(
                mediaLinkId = mediaLinkId,
                state = LifecycleState.FAILED,
                error = t.message ?: t::class.simpleName,
            )
            val failure = WorkerOutcome.Failure.ProviderFailure(
                providerId = "unknown",
                cause = t,
            )
            lifecycle.emit(LifecycleEvent.IdentifyFailed(mediaLinkId, failure))
            return failure
        }

        return when (result) {
            is MediaLinkMatchResult.Success -> {
                val firstMatch = result.matches.firstOrNull()
                if (firstMatch?.metadataId == null) {
                    // Identification ran but produced no usable metadataId
                    // (e.g. unimported preview). Treat as MATCHED nonetheless
                    // since findMetadataMatches(import=true) is the contract;
                    // when only previews are returned, we mark FAILED.
                    mediaLinkDao.setLifecycleState(
                        mediaLinkId = mediaLinkId,
                        state = LifecycleState.FAILED,
                        error = "no matches imported",
                    )
                    val failure = WorkerOutcome.Failure.ParserFailure("no matches imported")
                    lifecycle.emit(LifecycleEvent.IdentifyFailed(mediaLinkId, failure))
                    return failure
                }
                mediaLinkDao.setLifecycleState(mediaLinkId, LifecycleState.MATCHED)
                lifecycle.emit(LifecycleEvent.Identified(mediaLinkId, firstMatch.metadataId!!))
                queue.submit(
                    NewJobRow(
                        stage = Stage.ANALYZE,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = mediaLinkId.value,
                        targetPath = "/${link.directoryId.value}/${mediaLinkId.value}",
                        nextAttemptAt = System.currentTimeMillis(),
                    ),
                )
                WorkerOutcome.Success(Unit)
            }
            is MediaLinkMatchResult.NoMatchesFound,
            is MediaLinkMatchResult.NoSupportedFiles,
            is MediaLinkMatchResult.FileNameParseFailed,
            -> {
                mediaLinkDao.setLifecycleState(
                    mediaLinkId = mediaLinkId,
                    state = LifecycleState.FAILED,
                    error = result::class.simpleName,
                )
                val failure = WorkerOutcome.Failure.ParserFailure(
                    result::class.simpleName ?: "match failed",
                )
                lifecycle.emit(LifecycleEvent.IdentifyFailed(mediaLinkId, failure))
                failure
            }
        }
    }

    private suspend fun fanOutDirectory(directoryId: DirectoryId): WorkerOutcome<Unit> {
        // Directory targets do not identify in one shot; enqueue an
        // IDENTIFY job per unidentified MediaLink in the directory. Plan §2.1.
        val directory = libraryDao.fetchDirectory(directoryId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget
        val children = mediaLinkDao.findByBasePath(directory.filePath)
            .filter { it.metadataId == null }
        children.forEach { link ->
            queue.submit(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/${link.directoryId.value}/${link.id.value}",
                    nextAttemptAt = System.currentTimeMillis(),
                ),
            )
        }
        return WorkerOutcome.Success(Unit)
    }
}
