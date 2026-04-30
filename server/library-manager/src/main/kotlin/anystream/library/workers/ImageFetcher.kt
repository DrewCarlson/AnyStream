package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.commands.flatMap
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobQueue
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.PendingImageDownload
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.api.ProviderImageSource
import anystream.models.ImageType
import anystream.models.MetadataId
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
        val payload = job.row.payload
            ?: return WorkerOutcome.Failure.ParserFailure("FETCH_IMAGE job missing payload")
        val decoded = decodePayload(payload)
            ?: return WorkerOutcome.Failure.ParserFailure("FETCH_IMAGE payload malformed: $payload")

        val provider = (decoded.providerHint?.let { chain.byId(it) } ?: chain.firstOrNull())
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = decoded.providerHint ?: "",
                cause = NoSuchElementException("no provider available for image fetch"),
            )

        val source = ProviderImageSource(
            remoteUrl = decoded.remoteUrl,
            imageType = decoded.imageType,
        )

        return provider.fetchImageBytes(source).flatMap { bytes ->
            imageStore.save(
                metadataId = decoded.metadataId,
                rootMetadataId = decoded.rootMetadataId,
                imageType = decoded.imageType,
                bytes = bytes,
                source = provider.id,
                sourceUrl = decoded.remoteUrl,
            ).flatMap { _ -> WorkerOutcome.Success(Unit) }
        }.also {
            if (it is WorkerOutcome.Failure) {
                logger.warn(
                    "ImageFetcher failed for metadata {} type {} url={}: {}",
                    decoded.metadataId,
                    decoded.imageType,
                    decoded.remoteUrl,
                    it,
                )
            }
        }
    }

    internal data class Decoded(
        val metadataId: MetadataId,
        val rootMetadataId: MetadataId,
        val imageType: ImageType,
        val remoteUrl: String,
        val providerHint: String?,
    )

    companion object {
        internal fun decodePayload(payload: String): Decoded? {
            val metadataId = extract(payload, "metadataId") ?: return null
            val rootId = extract(payload, "rootMetadataId") ?: metadataId
            val typeStr = extract(payload, "imageType") ?: return null
            val url = extract(payload, "remoteUrl") ?: return null
            val type = runCatching { ImageType.valueOf(typeStr) }.getOrNull() ?: return null
            return Decoded(
                metadataId = MetadataId(metadataId),
                rootMetadataId = MetadataId(rootId),
                imageType = type,
                remoteUrl = url,
                providerHint = extract(payload, "provider"),
            )
        }

        private fun extract(payload: String, key: String): String? {
            val needle = "\"$key\""
            val idx = payload.indexOf(needle)
            if (idx < 0) return null
            val colon = payload.indexOf(':', idx + needle.length)
            if (colon < 0) return null
            val openQuote = payload.indexOf('"', colon)
            if (openQuote < 0) return null
            val sb = StringBuilder()
            var i = openQuote + 1
            while (i < payload.length) {
                val c = payload[i]
                if (c == '\\' && i + 1 < payload.length) {
                    sb.append(payload[i + 1])
                    i += 2
                    continue
                }
                if (c == '"') break
                sb.append(c)
                i++
            }
            return sb.toString()
        }
    }
}
