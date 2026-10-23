package anystream.components.activity

import androidx.compose.runtime.Composable
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.util.relativeTimeAgo
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * Sidebar's "Activity" section: header + list of [ActivityScanLine], or a
 * dashed empty state. The header's right-side "View" button navigates to
 * the full activity surface.
 */
@Composable
fun ActivitySidebarBlock(
    operations: List<OperationSummaryView>,
    onOpen: () -> Unit,
) {
    Div({ classes("as-activity-sidebar-section") }) {
        Div({ classes("as-activity-sidebar-header") }) {
            Span { Text("Activity") }
            Button({
                classes("as-activity-sidebar-view")
                onClick { onOpen() }
            }) {
                Text("View")
                BiIcon("bi-chevron-right")
            }
        }
        if (operations.isEmpty()) {
            Div({ classes("as-activity-sidebar-empty") }) {
                Span({ classes("as-activity-sidebar-empty-dot") })
                Text("Nothing running")
            }
        } else {
            Div({ classes("as-activity-sidebar-list") }) {
                operations.forEach { op -> ActivityScanLine(op) }
            }
        }
    }
}

/** Single in-progress scan line in the sidebar. Spinner + label + progress bar. */
@Composable
fun ActivityScanLine(op: OperationSummaryView) {
    val total = op.totalDescendants
    val done = op.doneCount + op.failedCount + op.cancelledCount
    val running = op.state == OperationStateView.Running
    val knowsTotal = total > 0
    val pct = if (knowsTotal) (done.toDouble() / total.toDouble() * 100.0).coerceIn(0.0, 100.0) else null
    val finishing = running && knowsTotal && done >= total

    Div({
        classes("as-activity-sidebar-line")
        attr("title", "Started ${relativeTimeAgo(op.startedAt)}")
    }) {
        Div({ classes("as-activity-sidebar-line-row") }) {
            Span({ classes("as-activity-sidebar-spinner") }) {
                BiIcon("bi-arrow-repeat")
            }
            Div({ classes("as-activity-sidebar-line-text") }) {
                Div({ classes("as-activity-sidebar-line-title") }) {
                    Text("${op.kind.label()} · ${op.libraryName ?: op.libraryId.value}")
                }
                Div({ classes("as-activity-sidebar-line-status") }) {
                    val text = when {
                        !knowsTotal -> "discovering files…"
                        finishing -> "finishing up…"
                        else -> "$done / $total"
                    }
                    Text(text)
                }
            }
        }
        if (pct != null && !finishing) {
            Div({ classes("as-activity-progress-thin") }) {
                Div({ attr("style", "width: ${pct.toInt()}%;") })
            }
        } else {
            // Indeterminate shimmer when totals aren't known yet.
            Div({ classes("as-activity-progress-shimmer") }) { Div { } }
        }
    }
}
