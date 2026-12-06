/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.problem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.api.ProblemReport
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.launch

data class ProblemReportsScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
)

@SingleIn(AppScope::class)
@Inject
class ProblemReportsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<ProblemReportsScreenProps, ProblemReportsScreenModel> {
    private class Content(
        client: AnyStreamClient,
    ) {
        var isLoaded by mutableStateOf(false)

        /** Older servers answer unknown paths with the web client. */
        var isUnsupported by mutableStateOf(false)
        val pager = CursorPager<ProblemReport, String> { cursor ->
            try {
                client.problems.getOwn(cursor).run { CursorPage(reports, nextCursor) }
            } catch (e: NoTransformationFoundException) {
                isUnsupported = true
                throw e
            }
        }
    }

    @Composable
    override fun model(props: ProblemReportsScreenProps): ProblemReportsScreenModel {
        val scope = rememberCoroutineScope()
        val content = remember { props.lastLoaded.content as? Content ?: Content(client).also { props.lastLoaded.content = it } }
        val pager = content.pager
        val state by pager.state.collectAsState()
        var refreshes by remember { mutableIntStateOf(0) }
        var isUpToDate by remember { mutableStateOf(false) }

        LaunchedEffect(refreshes) {
            pager.refresh()
            if (pager.state.value.failed) return@LaunchedEffect
            isUpToDate = true
            content.isLoaded = true
        }

        fun loadMore() {
            if (!pager.state.value.loading) scope.launch { pager.loadMore() }
        }

        return ProblemReportsScreenModel(
            reports = if (content.isLoaded) state.items else null,
            hasMore = state.hasMore,
            isLoading = state.loading,
            failure = when {
                !state.failed -> null
                content.isUnsupported -> "This server doesn't support problem reports yet."
                else -> "Couldn't load your reports."
            },
            onLoadMore = ::loadMore,
            onRetry = { if (isUpToDate) loadMore() else refreshes += 1 },
        )
    }
}
