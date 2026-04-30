package anystream.library.workers

import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.tables.references.METADATA
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobQueue
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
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
        val metadataId = MetadataId(job.row.targetId)
        val record = metadataDao.find(metadataId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget

        val providerId = record.providerId
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = "",
                cause = IllegalStateException("metadata $metadataId has no provider_id"),
            )

        val remoteId = RemoteId.parse(metadataId.value)
            ?: RemoteId.parse("$providerId:${record.mediaKind}:${metadataId.value}")
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = providerId,
                cause = IllegalStateException("could not derive RemoteId for $metadataId"),
            )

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
            return WorkerOutcome.Failure.ProviderFailure(providerId = providerId, cause = t)
        }

        return when (outcome) {
            is WorkerOutcome.Success -> {
                val mutation = outcome.value
                enqueueImageJobs(mutation.pendingImages)
                applyDepthFanOut(mutation, parseDepth(job.row.payload))
                // Persist next_refresh_at on the row (writer also sets it, but
                // belt-and-suspenders for callers that pass a writer-less stub).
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
                    db.update(METADATA)
                        .set(METADATA.NEXT_REFRESH_AT, nextAt.toEpochMilliseconds())
                        .where(METADATA.ID.eq(metadataId))
                        .executeAsync()
                        .await()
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
            val payload = encodePending(image)
            queue.submit(
                NewJobRow(
                    stage = Stage.FETCH_IMAGE,
                    targetKind = TargetKind.METADATA,
                    targetId = image.metadataId.value,
                    targetPath = "/metadata/${image.metadataId.value}",
                    payload = payload,
                    nextAttemptAt = now,
                ),
            )
        }
    }

    private suspend fun applyDepthFanOut(mutation: MetadataMutation, depth: RefreshDepth) {
        if (depth == RefreshDepth.SELF_ONLY) return
        if (mutation !is MetadataMutation.TvShow) return
        val now = System.currentTimeMillis()
        val targets: List<MetadataId> = when (depth) {
            RefreshDepth.SELF_AND_DIRECT_CHILDREN -> mutation.seasonIds
            RefreshDepth.SELF_AND_DESCENDANTS -> mutation.seasonIds + mutation.episodeIds
            RefreshDepth.SELF_ONLY -> return
        }
        for (id in targets) {
            queue.submit(
                NewJobRow(
                    stage = Stage.REFRESH_METADATA,
                    targetKind = TargetKind.METADATA,
                    targetId = id.value,
                    targetPath = "/metadata/${id.value}",
                    payload = "{\"depth\":\"SELF_ONLY\"}",
                    nextAttemptAt = now,
                ),
            )
        }
    }

    companion object {
        internal fun parseDepth(payload: String?): RefreshDepth {
            if (payload.isNullOrBlank()) return RefreshDepth.SELF_ONLY
            // Tiny hand-roll JSON read to avoid serialization noise.
            val depthIdx = payload.indexOf("\"depth\"")
            if (depthIdx < 0) return RefreshDepth.SELF_ONLY
            val colon = payload.indexOf(':', depthIdx)
            if (colon < 0) return RefreshDepth.SELF_ONLY
            val openQuote = payload.indexOf('"', colon)
            if (openQuote < 0) return RefreshDepth.SELF_ONLY
            val closeQuote = payload.indexOf('"', openQuote + 1)
            if (closeQuote < 0) return RefreshDepth.SELF_ONLY
            val raw = payload.substring(openQuote + 1, closeQuote)
            return runCatching { RefreshDepth.valueOf(raw) }.getOrDefault(RefreshDepth.SELF_ONLY)
        }

        internal fun encodePending(image: PendingImageDownload): String {
            val src = image.source
            val type = src.imageType.name
            val url = src.remoteUrl.replace("\\", "\\\\").replace("\"", "\\\"")
            return "{\"metadataId\":\"${image.metadataId.value}\"," +
                "\"rootMetadataId\":\"${image.rootMetadataId.value}\"," +
                "\"imageType\":\"$type\"," +
                "\"remoteUrl\":\"$url\"}"
        }
    }
}
