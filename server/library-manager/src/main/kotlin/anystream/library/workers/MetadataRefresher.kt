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
import anystream.db.MetadataDao
import anystream.db.tables.references.METADATA
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobQueue
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.MetadataMutation
import anystream.metadata.core.PendingImageDownload
import anystream.metadata.core.RefreshCadence
import anystream.models.LifecycleState
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.util.isRemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import kotlin.time.Clock

/**
 * `REFRESH_METADATA` stage worker. Resolves the [RemoteId] for a metadata
 * target, drives [CoreMetadataService.import] (which writes via
 * [anystream.metadata.core.MetadataWriter]), enqueues per-image FETCH_IMAGE
 * jobs, recomputes `metadata.next_refresh_at`, and fans out child refreshes
 * when [RefreshDepth] requests it.
 *
 * Plan §2.5 / Step 7.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class MetadataRefresher(
    private val coreMetadataService: CoreMetadataService,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val refreshCadence: RefreshCadence,
    private val queue: JobQueue,
    private val lifecycle: LifecyclePublisher,
    private val db: DSLContext,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.REFRESH_METADATA
    override val workerId: String = "metadata-refresher-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<Unit> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        if (job.row.targetKind != TargetKind.METADATA) {
            return WorkerOutcome.Failure.UnsupportedMediaKind
        }
        val targetIdInput = MetadataId(job.row.targetId)

        // Target id may be either the row's opaque id (existing rows) or a
        // RemoteId form (first-time imports queued by the IDENTIFY worker
        // before any row exists locally).
        val record = if (targetIdInput.isRemoteId) {
            metadataDao.findByRemoteId(targetIdInput.value)
        } else {
            metadataDao.find(targetIdInput)
        }
        // Existing row uses its stored `remote_id`; first-time import parses
        // it from the target id directly.
        val remoteId = (record?.remoteId ?: targetIdInput.value.takeIf { targetIdInput.isRemoteId })
            ?.let { RemoteId.parse(it) }
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = record?.providerId ?: "",
                cause = IllegalStateException("could not derive RemoteId for $targetIdInput"),
            )
        val metadataId = record?.id ?: targetIdInput

        // Drop any READY MediaLinks bound to this metadata to MATCHED while
        // we rewrite the canonical row.
        val existingLinks = mediaLinkDao.findByMetadataId(metadataId)
        val priorReadyLinkIds = existingLinks
            .filter { it.lifecycleState == LifecycleState.READY.name }
            .map { it.id }
        priorReadyLinkIds.forEach { mediaLinkDao.setLifecycleState(it, LifecycleState.MATCHED) }

        val outcome = try {
            coreMetadataService.import(remoteId)
        } catch (t: Throwable) {
            logger.error("Refresh failed importing $remoteId", t)
            return WorkerOutcome.Failure.ProviderFailure(providerId = remoteId.provider, cause = t)
        }

        return when (outcome) {
            is WorkerOutcome.Success -> {
                val mutation = outcome.value
                enqueueImageJobs(mutation.pendingImages)
                val depth = job.row.payload
                    .decodeJobPayload<JobPayload.RefreshMetadata>()
                    ?.depth ?: RefreshDepth.SELF_ONLY
                applyDepthFanOut(mutation, depth)
                // Refresh cadence is recomputed below only when we already have
                // a row at this id. For initial imports, MetadataWriter set
                // next_refresh_at as part of the upsert. Use the writer's
                // returned mutation id (the row's opaque id) — `metadataId`
                // before import may have been the RemoteId form for a
                // first-time import.
                if (record != null) {
                    runCatching {
                        val now = Clock.System.now()
                        val nextAt = refreshCadence.computeNextRefreshAt(
                            kind = record.mediaKind,
                            mediaType = record.mediaType,
                            status = null,
                            firstAirDate = if (record.mediaType == MediaType.TV_SHOW) record.firstAvailableAt else null,
                            lastAirDate = null,
                            nextAirDate = null,
                            releaseDate = if (record.mediaType == MediaType.MOVIE) record.firstAvailableAt else null,
                            now = now,
                        )
                        db
                            .update(METADATA)
                            .set(METADATA.NEXT_REFRESH_AT, nextAt.toEpochMilliseconds())
                            .where(METADATA.ID.eq(mutation.metadataId))
                            .executeAsync()
                            .await()
                    }
                }
                priorReadyLinkIds.forEach { id ->
                    mediaLinkDao.setLifecycleState(id, LifecycleState.READY)
                    lifecycle.emit(LifecycleEvent.Refreshed(id))
                }
                WorkerOutcome.Success(Unit)
            }

            is WorkerOutcome.Failure -> {
                priorReadyLinkIds.forEach { id ->
                    mediaLinkDao.setLifecycleState(id, LifecycleState.READY)
                }
                outcome
            }
        }
    }

    private suspend fun enqueueImageJobs(pending: List<PendingImageDownload>) {
        val now = System.currentTimeMillis()
        for (image in pending) {
            queue.submit(
                NewJobRow(
                    stage = Stage.FETCH_IMAGE,
                    targetKind = TargetKind.METADATA,
                    targetId = image.metadataId.value,
                    targetPath = "/metadata/${image.metadataId.value}",
                    payload = JobPayload.FetchImage(image).encode(),
                    nextAttemptAt = now,
                ),
            )
        }
    }

    private suspend fun applyDepthFanOut(
        mutation: MetadataMutation,
        depth: RefreshDepth,
    ) {
        if (depth == RefreshDepth.SELF_ONLY) return
        if (mutation !is MetadataMutation.TvShow) return
        val now = System.currentTimeMillis()
        val targets: List<MetadataId> = when (depth) {
            RefreshDepth.SELF_AND_DIRECT_CHILDREN -> mutation.seasonIds
            RefreshDepth.SELF_AND_DESCENDANTS -> mutation.seasonIds + mutation.episodeIds
            RefreshDepth.SELF_ONLY -> return
        }
        val childPayload = JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY).encode()
        for (id in targets) {
            queue.submit(
                NewJobRow(
                    stage = Stage.REFRESH_METADATA,
                    targetKind = TargetKind.METADATA,
                    targetId = id.value,
                    targetPath = "/metadata/${id.value}",
                    payload = childPayload,
                    nextAttemptAt = now,
                ),
            )
        }
    }
}
