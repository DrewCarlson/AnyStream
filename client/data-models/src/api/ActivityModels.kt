package anystream.models.api

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage
import kotlinx.serialization.Serializable

/**
 * Cross-boundary projection of the server's `ActivityEvent` sealed type. The
 * server-side variants carry types that aren't `@Serializable` (e.g. the
 * `Throwable` inside `WorkerOutcome.Failure`); this hierarchy carries only
 * primitives so a websocket client can deserialize cleanly without dragging
 * in `library-manager`.
 */
@Serializable
sealed interface ActivityEventView {

    @Serializable
    sealed interface Lifecycle : ActivityEventView {
        val mediaLinkId: MediaLinkId

        @Serializable
        data class Discovered(override val mediaLinkId: MediaLinkId) : Lifecycle

        @Serializable
        data class Identified(
            override val mediaLinkId: MediaLinkId,
            val metadataId: MetadataId,
        ) : Lifecycle

        @Serializable
        data class Analyzed(override val mediaLinkId: MediaLinkId) : Lifecycle

        @Serializable
        data class Enriched(override val mediaLinkId: MediaLinkId) : Lifecycle

        @Serializable
        data class Refreshed(override val mediaLinkId: MediaLinkId) : Lifecycle

        @Serializable
        data class IdentifyFailed(
            override val mediaLinkId: MediaLinkId,
            val failureKind: String,
            val failureDetail: String?,
        ) : Lifecycle

        @Serializable
        data class FailedAtStage(
            override val mediaLinkId: MediaLinkId,
            val stage: Stage,
            val failureKind: String,
            val failureDetail: String?,
        ) : Lifecycle
    }

    @Serializable
    sealed interface JobQueue : ActivityEventView {
        val jobId: Long

        @Serializable
        data class Enqueued(override val jobId: Long, val stage: Stage) : JobQueue

        @Serializable
        data class Claimed(override val jobId: Long, val workerId: String) : JobQueue

        @Serializable
        data class Completed(override val jobId: Long) : JobQueue

        @Serializable
        data class Failed(override val jobId: Long, val error: String) : JobQueue

        @Serializable
        data class Cancelled(override val jobId: Long) : JobQueue
    }
}
