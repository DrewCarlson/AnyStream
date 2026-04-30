package anystream.models.api

import anystream.models.LifecycleState
import anystream.models.Stage
import kotlinx.serialization.Serializable

/**
 * Wire mirror of the server-side `JobState` enum. Kept here so the client can
 * deserialize a [JobView] without depending on `library-manager` internals.
 */
@Serializable
enum class JobState {
    PENDING,
    RUNNING,
    FAILED,
    DONE,
    CANCELLED,
}

/**
 * Wire form of `JobRow` used by the `/api/jobs` endpoints. The server-side
 * `JobRow` carries server-only types (e.g. `TargetKind`); the view flattens
 * those to plain strings so cross-module deserialization is trivial.
 */
@Serializable
data class JobView(
    val id: Long,
    val stage: Stage,
    val targetKind: String,
    val targetId: String,
    val targetPath: String,
    val state: JobState,
    val attemptCount: Int,
    val maxAttempts: Int,
    val lastError: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long?,
)

@Serializable
data class JobLogEntryView(
    val at: Long,
    val event: String,
    val detail: String?,
)

/**
 * Wire form of the server's `ProgressSnapshot`. Map keys for the
 * per-(state, stage) histogram are encoded as `"<state>:<stage>"` strings so
 * the JSON shape stays trivial.
 */
@Serializable
data class ProgressSnapshotView(
    val activeJobCount: Int,
    val pendingJobCount: Int,
    val recentlyCompletedJobs: List<JobView>,
    val mediaLinkLifecycleCounts: Map<LifecycleState, Int>,
    val perStageActiveCounts: Map<Stage, Int>,
)

/**
 * Used by `GET /api/jobs/counts`. The server collapses the
 * `(JobState, Stage)` map into a string-keyed map so JSON serialization stays
 * trivial. Keys are formatted `"<state>:<stage>"` (e.g. `"RUNNING:DISCOVER"`).
 */
@Serializable
data class JobCountsView(
    val byStateStage: Map<String, Int>,
)
