package anystream.components.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.models.MediaKind
import anystream.models.api.FolderView
import anystream.models.api.OperationSummaryView
import anystream.models.api.OperationStateView
import anystream.util.relativeTimeAgo
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * Unified per-folder row. Same layout for active and idle; only the right
 * side and accent change. Tone comes from the library's MediaKind.
 */
@Composable
fun FolderCard(
    folder: FolderView,
    libraryName: String,
    mediaKind: MediaKind,
    onOpen: () -> Unit,
    onRescan: () -> Unit = {},
    onCancel: () -> Unit = {},
) {
    var hover by remember { mutableStateOf(false) }
    val activeOp = folder.activeOperation
    val active = activeOp != null && activeOp.state == OperationStateView.Running
    val typeMeta = libraryTypeMeta(mediaKind)

    Div({
        classes("as-folder-card")
        if (active) classes("active")
        if (hover) classes("hover")
        onMouseEnter { hover = true }
        onMouseLeave { hover = false }
        onClick { onOpen() }
    }) {
        if (active) {
            Div({ classes("as-folder-card-rail") })
        }
        // Library type icon
        Div({
            classes("as-folder-card-icon")
            attr("style", "color: ${typeMeta.tone};")
        }) {
            BiIcon(typeMeta.icon)
        }

        // Left block — name + path + secondary stats
        Div({ classes("as-folder-card-info") }) {
            Div({ classes("as-folder-card-title-line") }) {
                Span({ classes("as-folder-card-library") }) { Text(libraryName) }
                Span({ classes("as-folder-card-sep") }) { Text("·") }
                Span({ classes("as-folder-card-path") }) { Text(folder.path) }
            }
            Div({ classes("as-folder-card-stats") }) {
                Span { Text("${folder.itemsCount.formatted()} items") }
                if (folder.brokenCount > 0) {
                    Span {
                        Span({ classes("tone-broken") }) { Text(folder.brokenCount.toString()) }
                        Text(" broken")
                    }
                }
                if (folder.unmatchedCount > 0) {
                    Span {
                        Span({ classes("tone-unmatched") }) { Text(folder.unmatchedCount.toString()) }
                        Text(" unmatched")
                    }
                }
            }
        }

        // Right block — active progress or last-scan timestamp
        Div({ classes("as-folder-card-right") }) {
            if (active) {
                ActiveOperationDetail(activeOp)
            } else {
                Div({ classes("as-folder-card-idle-time") }) {
                    val text = folder.lastScanCompletedAt
                        ?.let { "Last scan ${relativeTimeAgo(it)}" }
                        ?: "Never scanned"
                    Text(text)
                }
            }
        }

        // Actions
        Div({
            classes("as-folder-card-actions")
            onClick { it.stopPropagation() }
        }) {
            if (active) {
                IconBtn("bi-x", "Cancel") { onCancel() }
            } else {
                IconBtn("bi-arrow-clockwise", "Rescan", visibleOnHover = !hover) { onRescan() }
            }
            IconBtn("bi-chevron-right", "Open") { onOpen() }
        }
    }
}

@Composable
private fun ActiveOperationDetail(op: OperationSummaryView) {
    val total = op.totalDescendants.coerceAtLeast(1)
    val done = op.doneCount + op.failedCount + op.cancelledCount
    val pct = (done.toDouble() / total.toDouble() * 100.0).coerceIn(0.0, 100.0)
    Div({ classes("as-folder-card-op-line") }) {
        Span({ classes("as-folder-card-live-tag") }) {
            Span({ classes("as-folder-card-live-dot") })
            Text(op.kind.label())
        }
        Span({ classes("as-folder-card-stage") }) {
            val stageName = op.dominantStage?.name?.lowercase()?.replaceFirstChar(Char::uppercaseChar) ?: "Working"
            Text(stageName)
            Span({ classes("as-folder-card-counts") }) {
                Text(" ${done.formatted()} / ${op.totalDescendants.formatted()}")
            }
        }
    }
    Div({ classes("as-folder-card-progress-row") }) {
        Div({ classes("as-folder-card-progress") }) {
            Div({
                classes("as-folder-card-progress-fill")
                attr("style", "width: ${pct.toInt()}%;")
            })
        }
        Span({ classes("as-folder-card-pct") }) {
            Text("${pct.toInt()}%")
        }
    }
}

@Composable
private fun IconBtn(icon: String, title: String, visibleOnHover: Boolean = false, onClick: () -> Unit) {
    Button({
        classes("as-iconbtn", "size-sm")
        if (visibleOnHover) classes("on-hover")
        attr("title", title)
        onClick { onClick() }
    }) {
        BiIcon(icon)
    }
}

private fun Int.formatted(): String = this.toString().reversed().chunked(3).joinToString(",").reversed()
