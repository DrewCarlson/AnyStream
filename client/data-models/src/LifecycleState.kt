package anystream.models

import kotlinx.serialization.Serializable

/**
 * Persisted lifecycle state for a `MediaLink`.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.1 for
 * the canonical state diagram.
 */
@Serializable
enum class LifecycleState {
    NEW,
    SCANNED,
    MATCHED,
    ANALYZED,
    ENRICHED,
    READY,
    FAILED,
    SKIPPED,
    STALE,
}
