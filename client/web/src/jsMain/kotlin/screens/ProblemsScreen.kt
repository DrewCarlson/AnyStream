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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.components.CardLink
import anystream.components.ControlSelect
import anystream.components.Dialog
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.PlaybackMethod
import anystream.models.ProblemType
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemDetails
import anystream.models.api.ProblemReport
import anystream.presentation.problem.ProblemReportsScreenPresenter
import anystream.presentation.problem.ProblemReportsScreenProps
import anystream.presentation.problem.heading
import anystream.presentation.problem.label
import anystream.presentation.problem.stateLabel
import anystream.presentation.problem.summary
import anystream.presentation.server.reasonLabel
import anystream.routing.OverviewPage
import anystream.screens.settings.overview.OverviewPageFrame
import anystream.screens.settings.sections.SettingsButton
import anystream.util.formatted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul

private const val ICON = "bi-flag"

/** What the user who is signed in has reported. */
@Composable
internal fun OwnReports() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { ProblemReportsScreenPresenter(client) }
    val model = presenter.model(remember { ProblemReportsScreenProps() })
    ReportList(
        reports = model.reports,
        empty = {
            P({ classes("as-setting-hint") }) {
                Text("No reported problems. You can report one from a title's page or the player.")
            }
        },
        failure = model.failure,
        hasMore = model.hasMore,
        isLoading = model.isLoading,
        onRetry = model.onRetry,
        onLoadMore = model.onLoadMore,
    ) { ReportRow(it) }
}

/** What everybody has reported, for those who manage the libraries. */
@Composable
internal fun AllReports() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var showsClosed by remember { mutableStateOf<Boolean?>(false) }
    var type by remember { mutableStateOf<ProblemType?>(null) }
    var refreshes by remember { mutableStateOf(0) }
    var answered by remember { mutableStateOf<ProblemReport?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    val pager = remember(client, showsClosed, type) {
        CursorPager<ProblemReport, String> { cursor ->
            client.problems.getAll(showsClosed, type, cursor).run { CursorPage(reports, nextCursor) }
        }
    }
    var hasLoaded by remember(pager) { mutableStateOf(false) }
    val page by pager.state.collectAsState()
    LaunchedEffect(pager, refreshes) {
        pager.refresh()
        if (!pager.state.value.failed) hasLoaded = true
    }

    /** @param answer null to keep the one it has. */
    fun change(
        report: ProblemReport,
        isClosed: Boolean,
        answer: String? = null,
        onChanged: () -> Unit = {},
        onEnd: () -> Unit = {},
    ) {
        scope.launch {
            try {
                client.problems.answer(report.id, ProblemAnswerBody(answer, isClosed))
                // It stays in sight, also when it doesn't match the filter anymore.
                pager.update { shown ->
                    if (shown.id != report.id) return@update shown
                    shown.copy(answer = if (answer == null) shown.answer else answer.ifEmpty { null }, isClosed = isClosed)
                }
                onChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't change the report", ToastLevel.Error, "Check your connection and try again.")
            } finally {
                onEnd()
            }
        }
    }

    /** The dialog stays open until the server has the answer, so that the text isn't lost. */
    fun save(
        report: ProblemReport,
        answer: String,
        isClosed: Boolean,
    ) {
        if (isSaving) return
        isSaving = true
        change(
            report = report,
            isClosed = isClosed,
            answer = answer,
            onChanged = { if (answered?.id == report.id) answered = null },
            onEnd = { isSaving = false },
        )
    }

    val kinds = listOf<Pair<ProblemType?, String>>(null to "All") + ProblemType.entries.map { it to it.label }
    OverviewPageFrame(
        page = OverviewPage.PROBLEMS,
        actions = {
            ControlSelect("Show", listOf(false to "Open", true to "Closed", null to "All"), showsClosed) { showsClosed = it }
            ControlSelect("Problem", kinds, type) { type = it }
        },
    ) {
        ReportList(
            reports = page.items.takeIf { hasLoaded },
            empty = {
                EmptyState(ICON, if (showsClosed == false) "No open problems" else "No problems", "Problems that users report appear here.")
            },
            failure = "Couldn't load the problem reports.".takeIf { page.failed },
            hasMore = page.hasMore,
            isLoading = page.loading,
            onRetry = { if (hasLoaded) scope.launch { pager.loadMore() } else refreshes += 1 },
            onLoadMore = { scope.launch { pager.loadMore() } },
        ) { report ->
            ReportRow(report) {
                SettingsButton("Answer", "Answer the report about ${report.heading}") { answered = report }
                if (report.isClosed) {
                    SettingsButton("Reopen", "Reopen the report about ${report.heading}") { change(report, isClosed = false) }
                } else {
                    SettingsButton("Close", "Close the report about ${report.heading}") { change(report, isClosed = true) }
                }
            }
        }
    }
    answered?.let { report ->
        AnswerDialog(
            report = report,
            isSaving = isSaving,
            onSave = { answer, isClosed -> save(report, answer, isClosed) },
            onClose = { answered = null },
        )
    }
}

/** @param reports null until they are loaded. */
@Composable
private fun ReportList(
    reports: List<ProblemReport>?,
    empty: @Composable () -> Unit,
    failure: String?,
    hasMore: Boolean,
    isLoading: Boolean,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    row: @Composable (ProblemReport) -> Unit,
) {
    if (!reports.isNullOrEmpty()) {
        Ul({ classes("list-unstyled") }) { reports.forEach { report -> key(report.id) { row(report) } } }
    }
    when {
        failure != null && reports.isNullOrEmpty() -> {
            ErrorState(failure.removeSuffix("."), body = null, onRetry)
        }

        failure != null -> {
            ErrorBar(failure, onRetry)
        }

        reports == null -> {
            Loading { ListRowsSkeleton(hasPicture = false) }
        }

        hasMore -> {
            Button({
                classes("as-btn-secondary", "as-list-more")
                type(ButtonType.Button)
                if (isLoading) disabled()
                onClick { onLoadMore() }
            }) { Text("Show more") }
        }

        reports.isEmpty() -> {
            empty()
        }
    }
}

@Composable
private fun ReportRow(
    report: ProblemReport,
    actions: (@Composable () -> Unit)? = null,
) {
    Li({ classes("as-list-row", "as-problem-row") }) {
        Div({ classes("as-list-text") }) {
            H2 {
                val id = report.metadataId
                if (id == null) Text(report.heading) else CardLink("/media/$id", {}) { Text(report.heading) }
                Span({ classes("as-list-tag") }) { Text(report.stateLabel) }
            }
            P { Text(report.summary) }
            if (report.text.isNotEmpty()) MultilineText(report.text)
            report.answer?.let { MultilineText("Answer: $it") }
            report.details?.facts()?.forEach { P { Text(it) } }
        }
        if (actions != null) Div({ classes("as-list-row-actions") }) { actions() }
    }
}

@Composable
private fun MultilineText(text: String) {
    P({ classes("as-problem-text") }) { Text(text) }
}

private fun ProblemDetails.facts(): List<String> {
    val method = when (method) {
        PlaybackMethod.DIRECT -> "Direct play"
        PlaybackMethod.HLS_COPY -> "Direct stream"
        PlaybackMethod.HLS_PARTIAL -> "Partly transcoded"
        PlaybackMethod.HLS_FULL -> "Transcoded"
        null -> null
    }
    val playback = listOfNotNull(
        position?.let { "At ${it.formatted()}" },
        method,
        reasonLabel(reasons),
    )
    return listOf(
        listOfNotNull(user.displayName, device, client).joinToString(" · "),
        playback.joinToString(" · "),
        filePath.orEmpty(),
    ).filter(String::isNotEmpty)
}

@Composable
private fun AnswerDialog(
    report: ProblemReport,
    isSaving: Boolean,
    onSave: (answer: String, isClosed: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf(report.answer.orEmpty()) }
    Dialog("Answer ${report.details?.user?.displayName ?: "the report"}", onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                onSave(text.trim(), true)
            }
        }) {
            Label(null, { classes("as-dialog-field") }) {
                Text("Answer")
                TextArea(text) {
                    classes("form-control")
                    attr("rows", "4")
                    maxLength(MAX_PROBLEM_TEXT_LENGTH)
                    onInput { text = it.value }
                }
            }
            Div({ classes("as-dialog-actions", "flex-wrap") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    if (isSaving) disabled()
                    onClick { onSave(text.trim(), report.isClosed) }
                }) { Text("Save") }
                if (!report.isClosed) {
                    Button({
                        classes("as-btn-primary")
                        type(ButtonType.Submit)
                        if (isSaving) disabled()
                    }) { Text("Save and close") }
                }
            }
        }
    }
}
