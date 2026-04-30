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
import anystream.media.scanner.MediaFileScanner
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.Stage
import anystream.models.api.MediaScanResult
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import org.slf4j.LoggerFactory

/**
 * `DISCOVER` stage worker. Walks a target (Library / Directory) using
 * [MediaFileScanner], promotes newly-inserted [MediaLink]s to
 * [LifecycleState.SCANNED], and enqueues an `IDENTIFY` follow-up job per
 * fresh link.
 *
 * Plan §2.1 + §2.7. Discovery is the only stage that touches the
 * filesystem. It does not call the identifier directly; it fans out via the
 * queue.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class Discoverer(
    private val scanner: MediaFileScanner,
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val queue: JobQueue,
    private val lifecycle: LifecyclePublisher,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.DISCOVER
    override val workerId: String = "discoverer-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<Unit> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }

        return try {
            when (job.row.targetKind) {
                TargetKind.LIBRARY -> discoverLibrary(LibraryId(job.row.targetId))
                TargetKind.DIRECTORY -> discoverDirectory(DirectoryId(job.row.targetId))
                else -> WorkerOutcome.Failure.UnsupportedMediaKind
            }
        } catch (t: Throwable) {
            logger.error("Discoverer failed on ${job.row.targetKind}/${job.row.targetId}", t)
            WorkerOutcome.Failure.IoFailure(cause = t, message = t.message)
        }
    }

    private suspend fun discoverLibrary(libraryId: LibraryId): WorkerOutcome<Unit> {
        // Library targets discover all of their root directories.
        val rootDirectories = libraryDao.fetchLibraryRootDirectories(libraryId)
        if (rootDirectories.isEmpty()) return WorkerOutcome.Failure.NoLibraryForTarget
        rootDirectories.forEach { directory ->
            val outcome = discoverDirectory(directory.id)
            if (outcome is WorkerOutcome.Failure) return outcome
        }
        return WorkerOutcome.Success(Unit)
    }

    private suspend fun discoverDirectory(directoryId: DirectoryId): WorkerOutcome<Unit> {
        val directory = libraryDao.fetchDirectory(directoryId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget

        val before = mediaLinkDao
            .findByBasePath(directory.filePath)
            .map { it.id }
            .toHashSet()

        val result = scanner.scan(directory)
        if (result is MediaScanResult.ErrorDatabaseException) {
            return WorkerOutcome.Failure.DatabaseFailure(
                message = "scanner: ${result.stacktrace.lineSequence().firstOrNull()}",
            )
        }
        if (result is MediaScanResult.ErrorAbsolutePathRequired ||
            result is MediaScanResult.ErrorFileNotFound ||
            result is MediaScanResult.ErrorNotInLibrary ||
            result is MediaScanResult.ErrorNothingToScan
        ) {
            return WorkerOutcome.Failure.IoFailure(
                cause = null,
                message = "scanner: ${result::class.simpleName}",
            )
        }

        // Anything in the directory subtree that is not in `before` is new.
        val current = mediaLinkDao.findByBasePath(directory.filePath)
        val newLinks = current.filter { it.id !in before }

        newLinks.forEach { link ->
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
            lifecycle.emit(LifecycleEvent.Discovered(link.id))
            // Fan out per-link IDENTIFY jobs. Path is best-effort; the
            // command coordinator's `lookupTargetPath` is the source of
            // truth for production rows but workers can mint a path locally
            // since the SqliteJobDao stores it as-is.
            queue.submit(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "${minimalLibraryPath(directory.libraryId)}/${link.id.value}",
                    nextAttemptAt = System.currentTimeMillis(),
                ),
            )
        }

        return WorkerOutcome.Success(Unit)
    }

    private fun minimalLibraryPath(libraryId: LibraryId): String = "/${libraryId.value}"
}
