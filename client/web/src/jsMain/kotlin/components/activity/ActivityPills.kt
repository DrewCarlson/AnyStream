package anystream.components.activity

import androidx.compose.runtime.Composable
import anystream.models.api.OperationKindView
import anystream.models.api.OperationStateView
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * Pill rendering Pending / Running / Completed / Failed / Cancelled / Partial.
 * Tone styling lives in the `as-activity-pill.tone-*` SCSS classes.
 */
@Composable
fun StatusPill(state: OperationStateView, sizeMd: Boolean = false) {
    val (label, tone) = when (state) {
        OperationStateView.Running -> "Running" to "running"
        OperationStateView.Completed -> "Completed" to "completed"
        OperationStateView.Failed -> "Failed" to "failed"
        OperationStateView.Cancelled -> "Cancelled" to "cancelled"
        OperationStateView.Partial -> "Partial" to "partial"
    }
    Span({
        classes("as-activity-pill", "tone-$tone")
        if (sizeMd) classes("size-md")
    }) { Text(label) }
}

/** Per-Item lifecycle pill: Discovered → Identified → Analyzed → Enriched → READY → Failed. */
@Composable
fun LifecyclePill(state: anystream.models.LifecycleState) {
    val (label, tone) = when (state) {
        anystream.models.LifecycleState.NEW -> "New" to "discovered"
        anystream.models.LifecycleState.SCANNED -> "Discovered" to "discovered"
        anystream.models.LifecycleState.MATCHED -> "Identified" to "identified"
        anystream.models.LifecycleState.ANALYZED -> "Analyzed" to "analyzed"
        anystream.models.LifecycleState.ENRICHED -> "Enriched" to "enriched"
        anystream.models.LifecycleState.READY -> "Ready" to "enriched"
        anystream.models.LifecycleState.FAILED -> "Failed" to "failed"
        anystream.models.LifecycleState.SKIPPED -> "Skipped" to "discovered"
        anystream.models.LifecycleState.STALE -> "Stale" to "discovered"
    }
    Span({ classes("as-lifecycle-pill", "tone-$tone") }) { Text(label) }
}

/** Bootstrap-icon class for an operation kind. */
fun OperationKindView.bootstrapIcon(): String = when (this) {
    OperationKindView.SCAN -> "bi-arrow-repeat"
    OperationKindView.REFRESH_METADATA -> "bi-stars"
    OperationKindView.REFETCH_IMAGES -> "bi-images"
    OperationKindView.IDENTIFY -> "bi-search"
    OperationKindView.OTHER -> "bi-three-dots"
}

/** Human label for an operation kind. */
fun OperationKindView.label(): String = when (this) {
    OperationKindView.SCAN -> "Scan"
    OperationKindView.REFRESH_METADATA -> "Refresh metadata"
    OperationKindView.REFETCH_IMAGES -> "Refetch images"
    OperationKindView.IDENTIFY -> "Identify"
    OperationKindView.OTHER -> "Operation"
}

/** Small "Manual" tag rendered next to operation labels when applicable. */
@Composable
fun ManualBadge() {
    Span({ classes("as-activity-manual-badge") }) { Text("Manual") }
}

/** Small inline icon helper. */
@Composable
fun BiIcon(icon: String, extraClasses: List<String> = emptyList()) {
    I({
        classes("bi", icon)
        extraClasses.forEach { classes(it) }
    })
}
