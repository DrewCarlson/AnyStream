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

import anystream.commands.WorkerOutcome
import anystream.commands.flatMap
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.ItemChange
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.library.jobs.decodeJobPayload
import anystream.library.observability.NotificationBus
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.PendingImageDownload
import anystream.metadata.core.ProviderChain
import anystream.models.ItemChangeKind
import anystream.models.Stage
import anystream.models.api.Notification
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
    private val notificationBus: NotificationBus,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val stage: Stage = Stage.FETCH_IMAGE
    override val workerId: String = "image-fetcher-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        val image = job.row.payload
            .decodeJobPayload<JobPayload.FetchImage>()
            ?.image
            ?: return WorkerOutcome.Failure.ParserFailure(
                "FETCH_IMAGE payload malformed: ${job.row.payload}",
            )

        val hint = image.source.hint
        val provider = (hint?.let { chain.byId(it) } ?: chain.firstOrNull())
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = hint ?: "",
                cause = NoSuchElementException("no provider available for image fetch"),
            )

        val outcome = provider
            .fetchImageBytes(image.source)
            .flatMap { bytes ->
                imageStore
                    .save(
                        metadataId = image.metadataId,
                        imageType = image.source.imageType,
                        bytes = bytes,
                        source = provider.id,
                        sourceUrl = image.source.remoteUrl,
                    ).flatMap { _ ->
                        WorkerOutcome.Success(
                            JobResult(
                                change = ItemChange(
                                    ItemChangeKind.IMAGES_UPDATED,
                                    image.source.imageType.name
                                        .lowercase(),
                                ),
                            ),
                        )
                    }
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
        if (outcome is WorkerOutcome.Success) {
            notificationBus.emit(
                Notification.MediaImageChanged(
                    metadataId = image.metadataId,
                    imageType = image.source.imageType,
                    version = System.currentTimeMillis(),
                ),
            )
        }
        return outcome
    }
}
