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
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.ItemChange
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.media.analyzer.MediaFileAnalyzer
import anystream.models.ItemChangeKind
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.Stage
import anystream.models.api.MediaAnalyzerResult
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.slf4j.LoggerFactory

/**
 * `ANALYZE` stage worker. Delegates to [MediaFileAnalyzer] to import
 * ffprobe stream details for the target media link, then advances state to
 * [LifecycleState.ANALYZED] and enqueues an `ENRICH` job.
 *
 * Plan §2.1.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class Analyzer(
    private val analyzer: MediaFileAnalyzer,
    private val mediaLinkDao: MediaLinkDao,
    private val queue: JobQueue,
    private val lifecycle: LifecyclePublisher,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.ANALYZE
    override val workerId: String = "analyzer-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        if (job.row.targetKind != TargetKind.MEDIA_LINK) {
            return WorkerOutcome.Failure.UnsupportedMediaKind
        }
        val mediaLinkId = MediaLinkId(job.row.targetId)
        val link = mediaLinkDao.findById(mediaLinkId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget

        val results = try {
            analyzer.analyzeMediaFiles(listOf(mediaLinkId), overwrite = false)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.error("Analyzer threw on $mediaLinkId", t)
            mediaLinkDao.setLifecycleState(mediaLinkId, LifecycleState.FAILED)
            val failure = WorkerOutcome.Failure.Problem(ProblemCode.FILE_UNREADABLE, t.message ?: t::class.simpleName)
            lifecycle.emit(LifecycleEvent.FailedAtStage(mediaLinkId, Stage.ANALYZE, failure))
            return failure
        }

        // Empty results == nothing to analyze (e.g. subtitle file already
        // had stream details, or extension isn't a video). Treat as success;
        // Enricher takes over.
        val firstError = results.firstOrNull {
            it is MediaAnalyzerResult.ErrorDatabaseException ||
                it is MediaAnalyzerResult.ProcessError ||
                it is MediaAnalyzerResult.ErrorFileNotFound
        }
        if (firstError != null) {
            mediaLinkDao.setLifecycleState(mediaLinkId, LifecycleState.FAILED)
            val failure = when (firstError) {
                is MediaAnalyzerResult.ErrorFileNotFound -> WorkerOutcome.Failure.Problem(ProblemCode.FILE_UNREADABLE, "File not found")

                is MediaAnalyzerResult.ProcessError -> WorkerOutcome.Failure.Problem(
                    ProblemCode.PROBE_FAILED,
                    "Couldn't read the video and audio streams",
                )

                else -> WorkerOutcome.Failure.Problem(ProblemCode.INTERNAL, firstError::class.simpleName)
            }
            lifecycle.emit(LifecycleEvent.FailedAtStage(mediaLinkId, Stage.ANALYZE, failure))
            return failure
        }

        mediaLinkDao.setLifecycleState(mediaLinkId, LifecycleState.ANALYZED)
        lifecycle.emit(LifecycleEvent.Analyzed(mediaLinkId))
        queue.submit(
            NewJobRow(
                stage = Stage.ENRICH,
                targetKind = TargetKind.MEDIA_LINK,
                targetId = mediaLinkId.value,
                targetPath = "/${link.directoryId.value}/${mediaLinkId.value}",
                libraryId = job.row.libraryId,
                directoryId = job.row.directoryId,
                trigger = job.row.trigger,
                rootJobId = job.rootJobIdForChildren,
                nextAttemptAt = System.currentTimeMillis(),
            ),
        )
        // The file of a title that was ready before has been replaced.
        val isReplaced = link.firstReadyAt != null && results.any { it is MediaAnalyzerResult.Success }
        return WorkerOutcome.Success(if (isReplaced) JobResult(change = ItemChange(ItemChangeKind.ANALYZED)) else JobResult.None)
    }
}
