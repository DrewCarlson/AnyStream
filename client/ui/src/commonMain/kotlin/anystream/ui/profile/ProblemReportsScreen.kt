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
package anystream.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import anystream.models.MetadataId
import anystream.models.api.ProblemReport
import anystream.presentation.problem.ProblemReportsScreenModel
import anystream.presentation.problem.heading
import anystream.presentation.problem.stateLabel
import anystream.presentation.problem.summary
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys

@Composable
internal fun ProblemReportsScreen(
    model: ProblemReportsScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reports = model.reports
    val failure = model.failure
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = "Your problem reports", onBackClick = onBackClick, modifier = Modifier.listWidth())
        when {
            reports == null && failure != null -> ErrorState(failure, model.onRetry)
            reports == null -> StatusScreen()
            reports.isEmpty() -> EmptyState("No reports yet. Report a problem from a title's page or the player.", Icons.Rounded.Flag)
            else -> ReportList(model, reports, onMediaClick)
        }
    }
}

@Composable
private fun ReportList(
    model: ProblemReportsScreenModel,
    reports: List<ProblemReport>,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().fadesAtEnds(state).scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        items(reports, key = { it.id }, contentType = { "report" }) { report ->
            ReportRow(
                report = report,
                onClick = report.metadataId?.let { { onMediaClick(it) } },
                isFirst = report === reports.first(),
            )
        }
        val failure = model.failure
        if (failure != null) {
            item(key = "failed") {
                RetryMessage(failure, model.onRetry, Modifier.listWidth())
            }
        } else if (model.hasMore) {
            item(key = "more") {
                LaunchedEffect(reports.size, model.isLoading) { if (!model.isLoading) model.onLoadMore() }
                SettingsMessage("Loading…", modifier = Modifier.listWidth())
            }
        }
    }
}

@Composable
private fun ReportRow(
    report: ProblemReport,
    /** Null when the title is gone. */
    onClick: (() -> Unit)?,
    isFirst: Boolean,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .listWidth()
            .padding(horizontal = Space.xs)
            .then(
                if (onClick == null) {
                    Modifier.scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {}
                } else {
                    Modifier
                        .keepsFocus(isFirst)
                        .focusShape(Corners.small)
                        .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
                },
            ).padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Text(report.heading, style = MaterialTheme.typography.titleMedium)
            Text(report.summary, style = MaterialTheme.typography.bodyMedium, color = secondary)
            if (report.text.isNotEmpty()) Text(report.text, style = MaterialTheme.typography.bodyMedium)
            report.answer?.let { Text("Answer: $it", style = MaterialTheme.typography.bodyMedium) }
        }
        Text(
            text = report.stateLabel,
            style = MaterialTheme.typography.labelLarge,
            color = if (report.isClosed) secondary else MaterialTheme.colorScheme.onSurface,
        )
    }
}
