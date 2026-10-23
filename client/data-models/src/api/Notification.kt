package anystream.models.api

import kotlinx.serialization.Serializable

/**
 * Wire mirror of the server's `OperationKind`. Drives the History view's
 * icon + label for each operation row.
 */
@Serializable
enum class OperationKindView {
    SCAN,
    REFRESH_METADATA,
    REFETCH_IMAGES,
    IDENTIFY,
    OTHER,
}

/** Wire mirror of the server's `JobTrigger`. */
@Serializable
enum class TriggerView { MANUAL, AUTO }
