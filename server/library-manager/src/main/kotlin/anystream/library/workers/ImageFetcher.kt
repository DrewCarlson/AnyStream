package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.commands.flatMap
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobQueue
import anystream.library.jobs.decodeJobPayload
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.PendingImageDownload
import anystream.metadata.core.ProviderChain
import anystream.models.Stage
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import org.slf4j.LoggerFactory

/**
 * `FETCH_IMAGE` worker. Decodes the queued [PendingImageDownload] payload,
 * routes the source through the configured [ProviderChain], and persists the
 * resulting bytes via [MetadataImageStore].
 *
 * Plan §2.5 / §2.6. Image refresh is its own stage, not coupled to text
 * refresh. Bounded global concurrency comes from the supervisor's pool size
 * (`workers.images`, default 8).
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class ImageFetcher(
    private val chain: ProviderChain,
    private val imageStore: MetadataImageStore,
    private val queue: JobQueue,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.FETCH_IMAGE
    override val workerId: String = "image-fetcher-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<Unit> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        val image = job.row.payload.decodeJobPayload<JobPayload.FetchImage>()?.image
            ?: return WorkerOutcome.Failure.ParserFailure(
                "FETCH_IMAGE payload malformed: ${job.row.payload}",
            )

        val hint = image.source.hint
        val provider = (hint?.let { chain.byId(it) } ?: chain.firstOrNull())
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = hint ?: "",
                cause = NoSuchElementException("no provider available for image fetch"),
            )

        return provider.fetchImageBytes(image.source).flatMap { bytes ->
            imageStore.save(
                metadataId = image.metadataId,
                rootMetadataId = image.rootMetadataId,
                imageType = image.source.imageType,
                bytes = bytes,
                source = provider.id,
                sourceUrl = image.source.remoteUrl,
            ).flatMap { _ -> WorkerOutcome.Success(Unit) }
        }.also {
            if (it is WorkerOutcome.Failure) {
                logger.warn(
                    "ImageFetcher failed for metadata {} type {} url={}: {}",
                    image.metadataId,
                    image.source.imageType,
                    image.source.remoteUrl,
                    it,
                )
            }
        }
    }
}
