/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemReport
import anystream.presentation.core.LastLoaded
import kotlinx.coroutines.launch

private class ProblemsContent(
    client: AnyStreamClient,
) {
    var showsClosed by mutableStateOf(false)
    var isLoaded by mutableStateOf(false)
    var isForbidden by mutableStateOf(false)
        private set

    /** Answers that weren't sent yet, by the id of their report. */
    val drafts = mutableStateMapOf<Int, String>()
    val pager = CursorPager<ProblemReport, String> { cursor ->
        try {
            client.problems.getAll(isClosed = showsClosed, cursor = cursor).run {
                isForbidden = false
                CursorPage(reports, nextCursor)
            }
        } catch (e: Throwable) {
            if (e.isForbidden) isForbidden = true
            throw e
        }
    }
}

@Composable
internal fun problems(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
    actions: ServerActions,
): ProblemsModel {
    val scope = rememberCoroutineScope()
    val content = remember { lastLoaded.content as? ProblemsContent ?: ProblemsContent(client).also { lastLoaded.content = it } }
    val pager = content.pager
    val state by pager.state.collectAsState()
    var refreshes by remember { mutableIntStateOf(0) }

    LaunchedEffect(content.showsClosed, refreshes) {
        pager.refresh()
        if (!pager.state.value.failed) content.isLoaded = true
    }

    fun loadMore() {
        if (!pager.state.value.loading) scope.launch { pager.loadMore() }
    }

    return ProblemsModel(
        isForbidden = content.isForbidden,
        reports = if (content.isLoaded) state.items else null,
        showsClosed = content.showsClosed,
        hasMore = state.hasMore,
        isLoading = state.loading,
        hasFailed = state.failed,
        feedback = actions.feedback,
        drafts = content.drafts.toMap(),
        onShowsClosedChanged = { showsClosed ->
            if (showsClosed != content.showsClosed) {
                content.isLoaded = false
                content.showsClosed = showsClosed
            }
        },
        onLoadMore = ::loadMore,
        onRetry = { if (content.isLoaded) loadMore() else refreshes += 1 },
        onAnswer = { report, answer, isClosed ->
            actions.run("Couldn't change the report. Try again.") {
                client.problems.answer(report.id, ProblemAnswerBody(answer, isClosed))
                // Another one can have been started meanwhile.
                if (content.drafts[report.id]?.trim() == answer) content.drafts.remove(report.id)
                if (isClosed != report.isClosed) {
                    pager.remove { it.id == report.id }
                } else if (answer != null) {
                    pager.update { if (it.id == report.id) it.copy(answer = answer.ifEmpty { null }) else it }
                }
                when {
                    isClosed == report.isClosed -> "Answer saved"
                    isClosed -> "Report closed"
                    else -> "Report reopened"
                }
            }
        },
        onDraftChanged = { report, text ->
            if (text == null) content.drafts.remove(report.id) else content.drafts[report.id] = text
        },
    )
}
