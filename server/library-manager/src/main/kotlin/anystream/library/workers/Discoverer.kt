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

import anystream.commands.JobId
import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.watcher.FileSystemWatcher
import anystream.media.processor.SupplementaryFileLinker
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
import java.nio.file.FileSystem
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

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
    private val fs: FileSystem,
    private val watcher: FileSystemWatcher,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.DISCOVER
    override val workerId: String = "discoverer-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }

        val rootJobId = job.rootJobIdForChildren
        val trigger = job.row.trigger
        return try {
            when (job.row.targetKind) {
                TargetKind.LIBRARY -> {
                    discoverLibrary(
                        libraryId = LibraryId(job.row.targetId),
                        path = job.row.payload
                            .decodeJobPayload<JobPayload.AddLibraryRoot>()
                            ?.path,
                        rootJobId = rootJobId,
                        trigger = trigger,
                    )
                }

                TargetKind.DIRECTORY -> {
                    val directoryId = DirectoryId(job.row.targetId)
                    if (job.row.payload.decodeJobPayload<JobPayload.RemoveLibraryRoot>() != null) {
                        removeDirectory(directoryId)
                    } else {
                        discoverDirectory(directoryId, rootJobId, trigger)
                    }
                }

                else -> {
                    WorkerOutcome.Failure.UnsupportedMediaKind
                }
            }
        } catch (t: Throwable) {
            logger.error("Discoverer failed on ${job.row.targetKind}/${job.row.targetId}", t)
            WorkerOutcome.Failure.IoFailure(cause = t, message = t.message)
        }
    }

    /**
     * `LIBRARY` targets carry an optional root path in the job payload. When
     * present, the discoverer ensures a [Directory] row exists for that path
     * under [libraryId] and scans only that subtree. When absent, it walks
     * every existing root for [libraryId] (used for "rescan everything").
     */
    private suspend fun discoverLibrary(
        libraryId: LibraryId,
        path: String?,
        rootJobId: JobId,
        trigger: anystream.library.jobs.JobTrigger,
    ): WorkerOutcome<JobResult> {
        if (path != null) {
            val resolved = runCatching { fs.getPath(path) }.getOrNull()
                ?: return WorkerOutcome.Failure.IoFailure(
                    cause = null,
                    message = "Invalid path '$path'",
                )
            if (!resolved.exists()) {
                return WorkerOutcome.Failure.IoFailure(cause = null, message = "Path does not exist: $path")
            }
            if (!resolved.isDirectory()) {
                return WorkerOutcome.Failure.IoFailure(cause = null, message = "Path is not a directory: $path")
            }
            val directoryId = ensureRootDirectory(libraryId, path)
                ?: return WorkerOutcome.Failure.NoLibraryForTarget
            return discoverDirectory(directoryId, rootJobId, trigger)
        }

        val rootDirectories = libraryDao.fetchLibraryRootDirectories(libraryId)
        if (rootDirectories.isEmpty()) return WorkerOutcome.Failure.NoLibraryForTarget
        // An unavailable root must not stop the remaining roots from being scanned.
        val outcomes = rootDirectories.map { directory -> discoverDirectory(directory.id, rootJobId, trigger) }
        return outcomes.firstOrNull { it is WorkerOutcome.Failure } ?: WorkerOutcome.Success(JobResult.None)
    }

    private suspend fun removeDirectory(directoryId: DirectoryId): WorkerOutcome<JobResult> {
        val directory = libraryDao.fetchDirectory(directoryId) ?: return WorkerOutcome.Success(JobResult.None)
        watcher.unwatch(directoryId)
        scanner.remove(directory)
        return WorkerOutcome.Success(JobResult.None)
    }

    /**
     * Find or create a root [Directory] at [path] under [libraryId].
     * Returns null when the path is already claimed by a different library.
     */
    private suspend fun ensureRootDirectory(
        libraryId: LibraryId,
        path: String,
    ): DirectoryId? {
        val existing = libraryDao.fetchDirectoryByPath(path)
        if (existing != null) {
            return if (existing.libraryId == libraryId) existing.id else null
        }
        return libraryDao.insertDirectory(parentId = null, libraryId = libraryId, path = path).id
    }

    private suspend fun discoverDirectory(
        directoryId: DirectoryId,
        rootJobId: JobId,
        trigger: anystream.library.jobs.JobTrigger,
    ): WorkerOutcome<JobResult> {
        val directory = libraryDao.fetchDirectory(directoryId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget
        // Before the scan, so that no file is missed in between.
        if (directory.parentId == null) watcher.watch(directory)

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
        queue.recordScanFiles(rootJobId, before.toList(), current.map { it.id })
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
                    libraryId = directory.libraryId,
                    directoryId = directory.id,
                    trigger = trigger,
                    rootJobId = rootJobId,
                    nextAttemptAt = System.currentTimeMillis(),
                ),
            )
        }

        // Covers files added after their video was processed and repairs wrong links.
        current
            .filterNot { it.descriptor.isMediaFileLink() }
            .map { it.directoryId }
            .distinct()
            .forEach { SupplementaryFileLinker.linkDirectory(libraryDao, mediaLinkDao, it) }

        return WorkerOutcome.Success(JobResult.None)
    }

    private fun minimalLibraryPath(libraryId: LibraryId): String = "/${libraryId.value}"
}
