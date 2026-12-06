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
import anystream.components.Dialog
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.media.MediaBackButton
import anystream.components.media.MediaEmpty
import anystream.models.Permission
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
import anystream.screens.settings.sections.FormMessage
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.reasonsLabel
import anystream.util.formatted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul

private const val OPEN = "open"
private const val CLOSED = "closed"

/** What the user has reported, and for those who manage the libraries what everybody has. */
@Composable
fun ProblemsScreen() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    Div({ classes("as-media-page", "as-media-page-plain") }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({ classes("as-person-header") }) { H1 { Text("Problem reports") } }
        }
        Div({ classes("as-person-titles") }) {
            if (Permission.check(Permission.ManageCollection, permissions.orEmpty())) AllReports() else OwnReports()
        }
    }
}

@Composable
private fun OwnReports() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { ProblemReportsScreenPresenter(client) }
    val model = presenter.model(remember { ProblemReportsScreenProps() })
    ReportList(
        reports = model.reports,
        empty = "Report a problem on the page of a title or in the player. The answer appears here.",
        failure = model.failure,
        hasMore = model.hasMore,
        isLoading = model.isLoading,
        onRetry = model.onRetry,
        onLoadMore = model.onLoadMore,
    ) { ReportRow(it) }
}

@Composable
private fun AllReports() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(OPEN) }
    var type by remember { mutableStateOf<ProblemType?>(null) }
    var refreshes by remember { mutableStateOf(0) }
    var answered by remember { mutableStateOf<ProblemReport?>(null) }
    val pager = remember(client, state, type) {
        val isClosed = if (state.isEmpty()) null else state == CLOSED
        CursorPager<ProblemReport, String> { cursor ->
            client.problems.getAll(isClosed, type, cursor).run { CursorPage(reports, nextCursor) }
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
    ) {
        scope.launch {
            try {
                client.problems.answer(report.id, ProblemAnswerBody(answer, isClosed))
                // It stays in sight, also when it doesn't match the filter anymore.
                pager.update { shown ->
                    if (shown.id != report.id) return@update shown
                    shown.copy(answer = if (answer == null) shown.answer else answer.ifEmpty { null }, isClosed = isClosed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't change the report", ToastLevel.Error, "Check your connection and try again.")
            }
        }
    }

    Div({ classes("d-flex", "flex-wrap", "gap-2", "mb-3") }) {
        Filter("State", listOf(OPEN to "Open", CLOSED to "Closed", "" to "Open and closed"), state) { state = it }
        Filter("Kind of problem", listOf("" to "All problems") + ProblemType.entries.map { it.name to it.label }, type?.name.orEmpty()) {
            type = ProblemType.entries.find { entry -> entry.name == it }
        }
    }
    ReportList(
        reports = page.items.takeIf { hasLoaded },
        empty = "There are no reports.",
        failure = "The reports could not be loaded.".takeIf { page.failed },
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
    answered?.let { report ->
        AnswerDialog(
            report = report,
            onSave = { answer, isClosed ->
                answered = null
                change(report, isClosed, answer)
            },
            onClose = { answered = null },
        )
    }
}

/** @param options the values with their names. */
@Composable
private fun Filter(
    label: String,
    options: List<Pair<String, String>>,
    value: String,
    onChange: (String) -> Unit,
) {
    Select({
        classes("form-select", "w-auto")
        attr("aria-label", label)
        onChange { event -> event.value?.let(onChange) }
    }) {
        options.forEach { (option, name) -> Option(option, { if (option == value) selected() }) { Text(name) } }
    }
}

/** @param reports null until they are loaded. */
@Composable
private fun ReportList(
    reports: List<ProblemReport>?,
    empty: String,
    failure: String?,
    hasMore: Boolean,
    isLoading: Boolean,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    row: @Composable (ProblemReport) -> Unit,
) {
    if (!reports.isNullOrEmpty()) {
        Ul({ classes("list-unstyled", "mb-3") }) { reports.forEach { report -> key(report.id) { row(report) } } }
    }
    when {
        failure != null -> {
            FormMessage(failure, isError = true)
            SettingsButton("Retry", onClick = onRetry)
        }

        reports == null -> {
            P { Text("Loading…") }
        }

        hasMore -> {
            SettingsButton("Load more", isEnabled = !isLoading, onClick = onLoadMore)
        }

        reports.isEmpty() -> {
            MediaEmpty(empty)
        }
    }
}

@Composable
private fun ReportRow(
    report: ProblemReport,
    actions: (@Composable () -> Unit)? = null,
) {
    Li({ classes("d-flex", "flex-wrap", "align-items-start", "gap-3", "border-bottom", "py-3") }) {
        Div({
            classes("flex-grow-1")
            style {
                property("overflow-wrap", "anywhere")
                property("flex-basis", "300px")
            }
        }) {
            Div {
                val id = report.metadataId
                if (id == null) Text(report.heading) else CardLink("/media/${id.value}", {}) { Text(report.heading) }
                Span({ classes("badge", "ms-2", if (report.isClosed) "text-bg-secondary" else "text-bg-primary") }) {
                    Text(report.stateLabel)
                }
            }
            Small({ classes("d-block", "text-secondary") }) { Text(report.summary) }
            if (report.text.isNotEmpty()) MultilineText(report.text)
            report.answer?.let { MultilineText("Answer: $it") }
            report.details?.facts()?.forEach { Small({ classes("d-block", "text-secondary") }) { Text(it) } }
        }
        if (actions != null) Div({ classes("d-flex", "gap-2") }) { actions() }
    }
}

@Composable
private fun MultilineText(text: String) {
    P({
        classes("my-2")
        style { property("white-space", "pre-line") }
    }) { Text(text) }
}

private fun ProblemDetails.facts(): List<String> {
    val method = when (method) {
        PlaybackMethod.DIRECT -> "played directly"
        PlaybackMethod.HLS_COPY -> "repackaged"
        PlaybackMethod.HLS_PARTIAL -> "partly converted"
        PlaybackMethod.HLS_FULL -> "converted"
        null -> null
    }
    val playback = listOfNotNull(
        position?.let { "At ${it.formatted()}" },
        method,
        reasonsLabel(reasons).ifEmpty { null },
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
                    onClick { onSave(text.trim(), report.isClosed) }
                }) { Text("Save") }
                if (!report.isClosed) {
                    Button({
                        classes("as-btn-primary")
                        type(ButtonType.Submit)
                    }) { Text("Save and close") }
                }
            }
        }
    }
}
