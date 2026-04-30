package anystream.commands

import anystream.models.LifecycleState
import kotlinx.serialization.Serializable

/**
 * Reason a command was rejected by the command coordinator.
 *
 * See plan §2.3.
 */
@Serializable
sealed interface RejectionReason {
    @Serializable
    data object UnsupportedMediaKind : RejectionReason

    @Serializable
    data object TargetNotFound : RejectionReason

    @Serializable
    data class ConflictsWithRunningJob(val runningJobId: JobId) : RejectionReason

    @Serializable
    data class InvalidTransition(val state: LifecycleState) : RejectionReason
}

/**
 * Result of submitting a [LibraryCommand] to the coordinator. See plan §2.4.
 */
@Serializable
sealed interface CommandAcceptance {
    @Serializable
    data class Accepted(val jobId: JobId) : CommandAcceptance

    @Serializable
    data class Replaced(val jobId: JobId, val supersededJobId: JobId) : CommandAcceptance

    @Serializable
    data class Coalesced(val jobId: JobId) : CommandAcceptance

    @Serializable
    data class Rejected(val reason: RejectionReason) : CommandAcceptance
}
