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
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobQueue
import anystream.library.jobs.TargetKind
import anystream.library.observability.MediaChangeNotifier
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import org.slf4j.LoggerFactory

/**
 * `ENRICH` stage worker. Initial scope (Step 4b): pair sibling subtitle and
 * image files in the same directory as the video link by setting their
 * `metadata_id` / `root_metadata_id` / `directory_id` to match the video.
 *
 * The terminal lifecycle transition for the pipeline lives here:
 * `ANALYZED → ENRICHED → READY`.
 *
 * Plan §2.1. Episode-level pairing and richer enrichment is Step 8.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class Enricher(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val queue: JobQueue,
    private val lifecycle: LifecyclePublisher,
    private val mediaChangeNotifier: MediaChangeNotifier,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.ENRICH
    override val workerId: String = "enricher-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<Unit> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        if (job.row.targetKind != TargetKind.MEDIA_LINK) {
            return WorkerOutcome.Failure.UnsupportedMediaKind
        }
        val videoId = MediaLinkId(job.row.targetId)
        val video = mediaLinkDao.findById(videoId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget

        if (video.descriptor != Descriptor.VIDEO && video.descriptor != Descriptor.AUDIO) {
            // Non-primary descriptors are paired by the video's enrichment
            // run; nothing to do here.
            return WorkerOutcome.Success(Unit)
        }

        val metadataId = video.metadataId
        val rootMetadataId = video.rootMetadataId ?: video.metadataId

        return try {
            if (metadataId != null) {
                val siblings = mediaLinkDao
                    .findByDirectoryId(video.directoryId)
                    .filter {
                        it.id != videoId &&
                            (it.descriptor == Descriptor.SUBTITLE || it.descriptor == Descriptor.IMAGE)
                    }
                if (siblings.isNotEmpty()) {
                    mediaLinkDao.updateMetadataIds(
                        siblings.map { sib ->
                            MediaLinkMetadataUpdate(
                                mediaLinkId = sib.id,
                                metadataId = metadataId,
                                rootMetadataId = rootMetadataId,
                            )
                        },
                    )
                    siblings.forEach { sib ->
                        mediaLinkDao.setLifecycleState(sib.id, LifecycleState.READY)
                    }
                }
            }

            mediaLinkDao.setLifecycleState(videoId, LifecycleState.ENRICHED)
            lifecycle.emit(LifecycleEvent.Enriched(videoId))
            // First-time visibility: if no other link under this root is
            // READY yet, this transition takes the show/movie's playable-link
            // count from 0 to 1, so emit ItemAdded for the root.
            val priorReadyCount = if (rootMetadataId != null) {
                mediaLinkDao
                    .findByRootMetadataIds(listOf(rootMetadataId))
                    .count { it.id != videoId && it.lifecycleState == LifecycleState.READY.name }
            } else {
                -1
            }
            mediaLinkDao.setLifecycleState(videoId, LifecycleState.READY)
            if (rootMetadataId != null && priorReadyCount == 0) {
                emitItemAdded(video.directoryId)
            }
            WorkerOutcome.Success(Unit)
        } catch (t: Throwable) {
            logger.error("Enricher failed on $videoId", t)
            mediaLinkDao.setLifecycleState(
                videoId,
                LifecycleState.FAILED,
                error = t.message ?: t::class.simpleName,
            )
            val failure = WorkerOutcome.Failure.DatabaseFailure(cause = t, message = t.message)
            lifecycle.emit(LifecycleEvent.FailedAtStage(videoId, Stage.ENRICH, failure))
            failure
        }
    }

    private suspend fun emitItemAdded(directoryId: DirectoryId) {
        val libraryId = libraryDao.fetchDirectory(directoryId)?.libraryId ?: return
        mediaChangeNotifier.itemAdded(libraryId)
    }
}
