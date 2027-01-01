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
package anystream.ui.server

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import anystream.models.MetadataId
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.models.api.ProblemReport
import anystream.presentation.problem.heading
import anystream.presentation.problem.summary
import anystream.presentation.server.ProblemsModel
import anystream.routing.OverviewPage
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.fittingInto
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus
import anystream.util.formatted

/** What the users have reported. */
@Composable
internal fun ProblemList(
    model: ProblemsModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
) {
    var openedId by remember { mutableStateOf<Int?>(null) }
    val reports = model.reports
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = OverviewPage.PROBLEMS.title, onBackClick = onBackClick, modifier = Modifier.listWidth())
        Row(Modifier.listWidth().padding(horizontal = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            ChoiceChip("Open", !model.showsClosed, { model.onShowsClosedChanged(false) }, Modifier.keepsFocus(isFirst = true))
            ChoiceChip("Closed", model.showsClosed, { model.onShowsClosedChanged(true) }, Modifier.keepsFocus())
        }
        when {
            reports == null && model.hasFailed -> ErrorState("Couldn't load the reports.", model.onRetry)

            reports == null -> StatusScreen()

            reports.isEmpty() && !model.hasMore -> EmptyState(
                message = if (model.showsClosed) "No closed reports" else "No open reports",
                icon = Icons.Rounded.Flag,
            )

            else -> ReportRows(model, reports, onClick = { openedId = it.id })
        }
    }
    reports?.firstOrNull { it.id == openedId }?.let { report ->
        ReportDialog(
            report = report,
            draft = model.drafts[report.id],
            onDraftChange = { model.onDraftChanged(report, it) },
            onAnswer = { answer, isClosed -> model.onAnswer(report, answer, isClosed) },
            onMediaClick = onMediaClick,
            onDismiss = { openedId = null },
        )
    }
}

@Composable
private fun ReportRows(
    model: ProblemsModel,
    reports: List<ProblemReport>,
    onClick: (ProblemReport) -> Unit,
) {
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().fadesAtEnds(state).scrollsToEnds(state),
        contentPadding = PaddingValues(top = Space.xs, bottom = Space.xs + navigationBarHeight()),
    ) {
        items(reports, key = { it.id }, contentType = { "report" }) { report -> ReportRow(report, onClick = { onClick(report) }) }
        if (model.hasFailed) {
            item(key = "failed") { RetryMessage("Couldn't load more reports.", model.onRetry, Modifier.listWidth()) }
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
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .listWidth()
            .padding(horizontal = Space.xs)
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(onClickLabel = "Open report", role = Role.Button, onClick = onClick)
            .padding(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
    ) {
        val secondary = MaterialTheme.colorScheme.onSurfaceVariant
        Text(report.heading, style = MaterialTheme.typography.titleMedium)
        Text(
            text = listOfNotNull(report.details?.user?.displayName, report.summary).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = secondary,
        )
        if (report.text.isNotEmpty()) {
            Text(report.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ReportDialog(
    report: ProblemReport,
    /** What was written before, but not saved. */
    draft: String?,
    /** Gets null when there is nothing to keep. */
    onDraftChange: (String?) -> Unit,
    /** The answer is null when it wasn't changed. */
    onAnswer: (answer: String?, isClosed: Boolean) -> Unit,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onDismiss: () -> Unit,
) {
    var answer by remember { mutableStateOf(TextFieldValue(draft ?: report.answer.orEmpty())) }
    val newAnswer = answer.text.trim().takeIf { it != report.answer.orEmpty() }

    // Everything else keeps the answer until it is saved.
    fun discard() {
        onDraftChange(null)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = ::discard,
        modifier = Modifier.arrowKeys(),
        title = { Text(report.heading) },
        text = {
            Column(Modifier.scrollsVertically(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(report.summary, style = MaterialTheme.typography.bodyMedium)
                if (report.text.isNotEmpty()) Text(report.text, style = MaterialTheme.typography.bodyLarge)
                ReportDetails(report)
                report.metadataId?.let { id ->
                    TextButton(
                        onClick = {
                            onDismiss()
                            onMediaClick(id)
                        },
                    ) { Text("Open details") }
                }
                OutlineTextField(
                    textFieldValue = answer,
                    onValueChange = {
                        answer = it.fittingInto(MAX_PROBLEM_TEXT_LENGTH)
                        onDraftChange(answer.text.takeIf { text -> text.trim() != report.answer.orEmpty() })
                    },
                    leadingIcon = null,
                    label = "Answer",
                    isError = false,
                    readOnly = false,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onAnswer(newAnswer, !report.isClosed)
                },
                modifier = Modifier.takesFocus(),
            ) { Text(if (report.isClosed) "Reopen" else "Close report") }
        },
        dismissButton = {
            if (newAnswer == null) {
                TextButton(onClick = ::discard) { Text("Cancel") }
            } else {
                TextButton(
                    onClick = {
                        onDismiss()
                        onAnswer(newAnswer, report.isClosed)
                    },
                ) { Text("Save answer") }
            }
        },
    )
}

/** Who reported it, and what helps to find the cause. */
@Composable
private fun ReportDetails(report: ProblemReport) {
    val details = report.details ?: return
    val device = listOfNotNull(details.device, details.client).distinct().joinToString(" · ")
    val position = details.position?.let { "At ${it.formatted()}" }
    listOfNotNull(details.user.displayName, device.ifEmpty { null }, position, details.filePath).forEach { text ->
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
