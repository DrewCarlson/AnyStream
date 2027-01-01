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
package anystream.components.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.ProblemFix
import anystream.client.util.filesLabel
import anystream.client.util.label
import anystream.client.util.text
import anystream.components.ErrorBar
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.media.count
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.ProblemCode
import anystream.models.api.ItemProblemView
import anystream.models.api.ProblemCountsView
import anystream.models.api.ProblemGroupResult
import anystream.util.relativeTimeAgo
import anystream.util.relativeTimeUntil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Files needing attention grouped by problem, each group with the action that fixes it. */
@Composable
fun ProblemGroups(
    libraryId: LibraryId? = null,
    directoryId: DirectoryId? = null,
    selected: ProblemCode? = null,
    onSelect: (ProblemCode?) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val pager = rememberActivityPager<ProblemCountsView, Unit>("problems", libraryId, directoryId, libraryId = libraryId) {
        CursorPage(listOf(client.activity.problemCounts(libraryId, directoryId)), null)
    }
    val page by pager.state.collectAsState()
    var busy by remember { mutableStateOf<ProblemCode?>(null) }
    val counts = page.items
        .firstOrNull()
        ?.counts
        .orEmpty()
        .filterKeys { it.needsAttention }
        .entries
        .sortedByDescending { it.value }
    if (counts.isEmpty()) {
        if (page.failed) ErrorBar("Couldn't load the problems.") { scope.launch { pager.refresh() } }
        return
    }

    Div({ classes("as-problem-groups") }) {
        counts.forEach { (code, count) ->
            val text = code.text()
            Div({
                classes("as-problem-group")
                if (code == selected) classes("selected")
                if (code.blocking) classes("blocking")
            }) {
                Button({
                    classes("as-problem-group-main")
                    attr("aria-pressed", (code == selected).toString())
                    onClick { onSelect(if (code == selected) null else code) }
                }) {
                    Span({ classes("as-problem-group-title") }) { Text(code.filesLabel(count)) }
                    Span({ classes("as-problem-group-explanation") }) { Text(text.explanation) }
                }
                if (text.fix != ProblemFix.Retry) {
                    Button({
                        classes("as-btn-secondary")
                        onClick { onSelect(code) }
                    }) { Text("Review files") }
                }
                // A later look up can find what was missing, but uncertain matches only have to be confirmed.
                if (text.fix == ProblemFix.Retry || text.fix == ProblemFix.Match) {
                    Button({
                        classes("as-btn-secondary")
                        if (busy != null) disabled()
                        onClick {
                            scope.launch {
                                busy = code
                                try {
                                    val result = client.activity.retryProblems(code, libraryId, directoryId)
                                    val details = result.skippedLabel() ?: text.title
                                    toaster.show("Retrying ${count(result.files, "file")}", ToastLevel.Info, details)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    toaster.show("Couldn't retry these files", ToastLevel.Error, "Check the library status and try again.")
                                } finally {
                                    busy = null
                                }
                            }
                        }
                    }) {
                        BiIcon("bi-arrow-clockwise")
                        Text(if (count == 1) "Retry" else "Retry all $count")
                    }
                }
            }
        }
    }
}

internal fun ProblemGroupResult.skippedLabel(): String? =
    skipped.takeIf { it > 0 }?.let { "${count(it, "file")} skipped, still being processed" }

/** One open problem on a file, with its explanation and its own fix. */
@Composable
fun ProblemCard(
    problem: ItemProblemView,
    busy: Boolean,
    onRetry: () -> Unit,
    onMatch: () -> Unit,
    onConfirm: () -> Unit,
    /** What is chosen for a file without a match. */
    matchLabel: String? = ProblemFix.Match.label,
) {
    val text = problem.code.text()
    Div({
        classes("as-problem-card")
        if (problem.code.blocking) classes("blocking")
    }) {
        Div({ classes("as-problem-card-head") }) {
            Span({ classes("as-problem-card-title") }) { Text(text.title) }
            Span({ classes("as-problem-card-meta") }) {
                Text(
                    listOfNotNull(
                        stageLabel(problem.stage),
                        problem.target.takeIf { it.isNotBlank() },
                        relativeTimeAgo(problem.lastAt),
                        problem.cause.label(),
                    ).joinToString(" · "),
                )
            }
        }
        Div({ classes("as-problem-card-explanation") }) { Text(text.explanation) }
        problem.retryAt?.let { Div({ classes("as-problem-card-meta") }) { Text("Retrying automatically ${relativeTimeUntil(it)}") } }
        problem.message?.takeIf { it.isNotBlank() }?.let { Div({ classes("as-problem-card-detail") }) { Text(it) } }
        (if (text.fix == ProblemFix.Match) matchLabel else text.fix.label)?.let { label ->
            Button({
                classes("as-btn-secondary")
                if (busy) disabled()
                onClick {
                    when (text.fix) {
                        ProblemFix.Retry -> onRetry()
                        ProblemFix.Match -> onMatch()
                        ProblemFix.Confirm -> onConfirm()
                        ProblemFix.None -> Unit
                    }
                }
            }) { Text(label) }
        }
    }
}

fun stageLabel(stage: anystream.models.Stage): String =
    when (stage) {
        anystream.models.Stage.DISCOVER -> "Folder scan"
        anystream.models.Stage.IDENTIFY -> "Matching"
        anystream.models.Stage.ANALYZE -> "Stream analysis"
        anystream.models.Stage.ENRICH -> "Library update"
        anystream.models.Stage.REFRESH_METADATA -> "Metadata refresh"
        anystream.models.Stage.FETCH_IMAGE -> "Artwork"
    }
