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

import anystream.books.BookDetailsUpdater
import anystream.commands.JobId
import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.DEFAULT_JOB_PRIORITY
import anystream.library.jobs.ItemChange
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.library.jobs.JobScope
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.VISIBLE_WORK_JOB_PRIORITY
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.MetadataMutation
import anystream.metadata.core.TitleLogos
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.ItemChangeKind
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.music.MusicDetailsUpdater
import anystream.util.isRemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * `REFRESH_METADATA` stage worker. Resolves the [RemoteId] for a metadata
 * target, drives [CoreMetadataService.import] (which writes via
 * [anystream.metadata.core.MetadataWriter]), enqueues per-image FETCH_IMAGE
 * jobs. Files keep their state, they can be played while their title is
 * refreshed. Children (seasons / episodes) are persisted inline by the
 * writer rather than fanned out as their own refresh jobs.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class MetadataRefresher(
    private val coreMetadataService: CoreMetadataService,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val imageStore: MetadataImageStore,
    private val queue: JobQueue,
    private val lifecycle: LifecyclePublisher,
    private val nfoExporter: NfoExporter,
    private val bookDetails: BookDetailsUpdater,
    private val musicDetails: MusicDetailsUpdater,
    private val logos: TitleLogos,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.REFRESH_METADATA
    override val workerId: String = "metadata-refresher-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult> {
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
        val isRequested = job.row.trigger == JobTrigger.MANUAL
        when (record?.mediaKind) {
            MediaKind.BOOK, MediaKind.AUDIOBOOK -> return finishLookup(record, bookDetails.update(record, isRequested))
            MediaKind.MUSIC -> return finishLookup(record, musicDetails.update(record, isRequested))
            else -> Unit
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

        val payload = job.row.payload.decodeJobPayload<JobPayload.RefreshMetadata>()

        val outcome = try {
            coreMetadataService.import(remoteId, isCurrent = payload?.isCurrent == true)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.error("Refresh failed importing $remoteId", t)
            return WorkerOutcome.Failure.ProviderFailure(providerId = remoteId.provider, cause = t)
        }

        return when (outcome) {
            is WorkerOutcome.Success -> {
                val mutation = outcome.value
                enqueueImageJobs(
                    mutation,
                    payload?.refetchImages == true,
                    job.rootJobIdForChildren,
                    JobScope(job.row.libraryId, job.row.directoryId),
                    job.row.trigger,
                )
                logos.request(mutation.metadataId, replaces = payload?.refetchImages == true)
                if (mutation is MetadataMutation.TvShow && !mutation.inserted) {
                    if (mutation.newEpisodeIds.isNotEmpty()) retryMissingEpisodes(mutation.metadataId, job)
                    metadataDao.deleteUnusedEpisodesOfFiles(mutation.metadataId)
                }
                publishRefresh(metadataId)
                nfoExporter.write(mutation.metadataId)
                WorkerOutcome.Success(JobResult(change = ItemChange(ItemChangeKind.METADATA_UPDATED)))
            }

            is WorkerOutcome.Failure -> {
                outcome
            }
        }
    }

    private suspend fun finishLookup(
        title: Metadata,
        failure: WorkerOutcome.Failure?,
    ): WorkerOutcome<JobResult> {
        if (failure != null) return failure
        publishRefresh(title.id)
        return WorkerOutcome.Success(JobResult(change = ItemChange(ItemChangeKind.METADATA_UPDATED)))
    }

    private suspend fun publishRefresh(metadataId: MetadataId) =
        mediaLinkDao
            .findByMetadataId(metadataId, ContentAccess.All)
            .filter { it.lifecycleState == LifecycleState.READY.name }
            .forEach { lifecycle.emit(LifecycleEvent.Refreshed(it.id)) }

    /** The voice actors of the movie or show [id] only come after its refresh. */
    suspend fun publishCast(id: MetadataId) {
        val title = metadataDao.find(id) ?: return
        // One file is enough to tell about the whole show.
        mediaLinkDao
            .findByRootMetadataIds(listOf(id), ContentAccess.All)
            .firstOrNull { it.lifecycleState == LifecycleState.READY.name }
            ?.let { lifecycle.emit(LifecycleEvent.Refreshed(it.id)) }
        nfoExporter.writeEdited(title)
    }

    /** Files can be in the library before the provider knows their episode. */
    private suspend fun retryMissingEpisodes(
        showId: MetadataId,
        job: ClaimedJob,
    ) {
        val missing = mediaLinkDao.findFilesMissingEpisode(showId).associateWith { null }
        // They have the title in their name until now.
        val named = mediaLinkDao.findFilesWithOwnEpisode(showId).associateWith { JobPayload.Recheck.encode() }
        for ((link, payload) in missing + named) {
            queue.submit(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/${link.directoryId.value}/${link.id.value}",
                    libraryId = job.row.libraryId,
                    directoryId = link.directoryId,
                    trigger = job.row.trigger,
                    payload = payload,
                    rootJobId = job.rootJobIdForChildren,
                    nextAttemptAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private suspend fun enqueueImageJobs(
        mutation: MetadataMutation,
        refetchImages: Boolean,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ) {
        if (mutation.pendingImages.isEmpty()) return
        val now = System.currentTimeMillis()
        val tier = tierResolver(mutation)
        // Skip slots already persisted on disk — the wire URL is stable, the
        // bytes hash to the same content, and `onConflictDoNothing` would drop
        // any duplicate insert anyway. One batched query beats N point reads.
        val alreadyFetched = if (refetchImages) {
            emptyMap()
        } else {
            imageStore.existingTypes(mutation.pendingImages.map { it.metadataId }.toSet())
        }
        for (image in mutation.pendingImages) {
            if (image.source.imageType in alreadyFetched.getOrDefault(image.metadataId, emptySet())) continue
            queue.submit(
                NewJobRow(
                    stage = Stage.FETCH_IMAGE,
                    targetKind = TargetKind.METADATA,
                    targetId = image.metadataId.value,
                    targetPath = "/metadata/${image.metadataId.value}",
                    libraryId = scope.libraryId,
                    directoryId = scope.directoryId,
                    trigger = trigger,
                    payload = JobPayload.FetchImage(image).encode(),
                    rootJobId = rootJobId,
                    priority = priorityFor(tier(image.metadataId), image.source.imageType),
                    nextAttemptAt = now,
                ),
            )
        }
    }

    private enum class ImageTier { PRIMARY, SECONDARY, TERTIARY }

    /**
     * Primary art (movie / show poster + backdrop) is what the home grid
     * renders, so it jumps the queue. Season art is mid-tier (show pages),
     * episode stills + non-poster types run at default priority.
     */
    private fun tierResolver(mutation: MetadataMutation): (MetadataId) -> ImageTier =
        when (mutation) {
            is MetadataMutation.Movie -> {
                { _ -> ImageTier.PRIMARY }
            }

            is MetadataMutation.TvShow -> {
                val showId = mutation.metadataId
                val seasonIds = mutation.seasonIds.toHashSet()
                val resolve: (MetadataId) -> ImageTier = { id ->
                    when {
                        id == showId -> ImageTier.PRIMARY
                        id in seasonIds -> ImageTier.SECONDARY
                        else -> ImageTier.TERTIARY
                    }
                }
                resolve
            }
        }

    private fun priorityFor(
        tier: ImageTier,
        type: ImageType,
    ): Int {
        val isPrimaryArt = type == ImageType.POSTER || type == ImageType.BACKDROP
        if (!isPrimaryArt) return DEFAULT_JOB_PRIORITY
        return when (tier) {
            ImageTier.PRIMARY -> VISIBLE_WORK_JOB_PRIORITY
            ImageTier.SECONDARY -> (VISIBLE_WORK_JOB_PRIORITY + DEFAULT_JOB_PRIORITY) / 2
            ImageTier.TERTIARY -> DEFAULT_JOB_PRIORITY
        }
    }
}
