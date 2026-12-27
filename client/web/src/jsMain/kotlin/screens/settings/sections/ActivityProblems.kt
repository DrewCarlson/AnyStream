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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import anystream.LocalAnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.CursorPage
import anystream.client.util.ProblemFix
import anystream.client.util.text
import anystream.components.CardLink
import anystream.components.ErrorBar
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.rememberActivityPager
import anystream.components.activity.rememberActivityRequests
import anystream.components.activity.skippedLabel
import anystream.components.media.count
import anystream.components.show
import anystream.models.MediaKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupView
import anystream.screens.admin.ProblemFolderPoster
import anystream.screens.admin.describeProblems
import anystream.screens.settings.fileAddress
import anystream.screens.settings.fileProblemAddress
import anystream.screens.settings.filesAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Duration.Companion.seconds

private const val GROUPS_SHOWN = 5

/** The shows and folders with the most files that need a decision, each with what most likely solves it. */
@Composable
internal fun ActivityProblems(snapshot: ActivitySnapshot) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val pager = rememberActivityPager<ProblemGroupListView, Int>("activity-problems") {
        CursorPage(listOf(client.activity.problemGroups(limit = GROUPS_SHOWN)), null)
    }
    val page by pager.state.collectAsState()
    val current by rememberUpdatedState(snapshot)
    LaunchedEffect(pager) {
        // During a scan the number changes with each file.
        snapshotFlow { current.attentionCount to current.attentionAt }.drop(1).collect {
            pager.refresh()
            delay(2.seconds)
        }
    }
    val groups = page.items.flatMap { it.groups }
    ActivityGroup("Needs attention", trailing = {
        CardLink(filesAddress(), { classes("as-activity-more") }) {
            Text(if (snapshot.attentionCount == 1) "Show file" else "Show all ${snapshot.attentionCount} files")
        }
    }) {
        if (page.failed) {
            ErrorBar("Couldn't load the files that need attention.") { scope.launch { pager.refresh() } }
        } else if (page.items.isEmpty()) {
            LoadingText()
        }
        if (groups.isNotEmpty()) {
            Ul({ classes("list-unstyled", "as-activity-list") }) {
                groups.forEach { group -> key(group.address) { ProblemGroupRow(group) } }
            }
        }
    }
}

/** A single file has everything on its own page. */
private val ProblemGroupView.address: String
    get() = mediaLinkId?.let { fileAddress(it.value) } ?: fileProblemAddress(directoryId?.value.orEmpty())

/** What solves most of the problems, null when only trying again can help. */
private fun ProblemGroupView.decision(): String? =
    when (
        problems
            .maxByOrNull { it.value }
            ?.key
            ?.text()
            ?.fix
    ) {
        ProblemFix.Match -> "Choose ${matchName()}"
        ProblemFix.Confirm -> if (files == 1) "Review match" else "Review matches"
        ProblemFix.None -> "Show files"
        ProblemFix.Retry, null -> null
    }

private fun ProblemGroupView.matchName(): String =
    when (mediaKind) {
        MediaKind.TV -> "show"
        MediaKind.MOVIE -> "movie"
        else -> "match"
    }

@Composable
private fun ProblemGroupRow(group: ProblemGroupView) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val requests = rememberActivityRequests()
    Li({ classes("as-activity-item") }) {
        ProblemFolderPoster(group)
        Div({ classes("as-activity-item-text") }) {
            CardLink(group.address, { classes("plain-link") }) { Text(group.name) }
            Div({ classes("as-activity-item-detail") }) { Text("${group.describeProblems()} · ${group.libraryName}") }
        }
        val decision = group.decision()
        when {
            group.processing > 0 && group.processing == group.files -> {
                Span({ classes("as-activity-item-detail") }) { Text("Processing…") }
            }

            decision != null -> {
                CardLink(group.address, {
                    classes("as-btn-secondary", "flex-shrink-0")
                    attr("aria-label", "$decision: ${group.name}")
                }) { Text(decision) }
            }

            else -> {
                SettingsButton("Try again", "Try again: ${group.name}", isEnabled = !requests.isBusy) {
                    requests.run("Couldn't try again") {
                        val file = group.mediaLinkId
                        val folder = group.directoryId
                        if (file != null) {
                            toaster.show(client.activity.retryItem(file), CommandAction.RetryProcessing, group.name)
                        } else if (folder != null) {
                            val result = client.activity.retryProblemGroup(folder)
                            toaster.show("Processing ${count(result.files, "file")} again", ToastLevel.Info, result.skippedLabel())
                        }
                        client.activityStore.invalidate(group.libraryId)
                    }
                }
            }
        }
    }
}
