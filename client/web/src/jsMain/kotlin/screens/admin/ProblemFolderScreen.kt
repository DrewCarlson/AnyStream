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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.filesLabel
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.EmptyState
import anystream.components.LinkedText
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.activity.ACTIVITY_PAGE
import anystream.components.activity.BiIcon
import anystream.components.activity.Disclosure
import anystream.components.activity.PageControls
import anystream.components.activity.rememberActivityPager
import anystream.components.activity.skippedLabel
import anystream.components.media.DOWNLOAD_FILE
import anystream.components.media.count
import anystream.components.media.rememberFileDownload
import anystream.components.settings.FooterButton
import anystream.components.settings.RenameDialog
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.models.ProblemCode
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ProblemFileView
import anystream.models.api.ProblemGroupDetailView
import anystream.models.api.ProblemGroupMatchBody
import anystream.models.api.ProblemGroupResult
import anystream.models.api.ProblemGroupView
import anystream.models.api.ProblemSectionView
import anystream.models.api.RenameScope
import anystream.presentation.rename.rememberRenameBrowser
import anystream.presentation.server.details
import anystream.routing.OverviewPage
import anystream.screens.CancelButton
import anystream.screens.settings.filesAddress
import app.softwork.routingcompose.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.min
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.jetbrains.compose.web.dom.Ul

private const val FILES_SHOWN = 100
private val YEAR_AND_TAGS = Regex("""\s*[(\[{].*$""")

private enum class FolderAction { Match, Retry, Keep }

/** The files that an action changes, of a season or of the whole folder. */
private data class ActionFiles(
    val section: String?,
    val name: String,
    val withProblem: Int,
    val unfinished: Int,
    val uncertain: Int,
    val total: Int,
    val isOneSeason: Boolean,
)

private fun ProblemGroupDetailView.allFiles() =
    ActionFiles(
        section = null,
        name = group.name,
        withProblem = group.files,
        unfinished = sections.sumOf { it.unfinished },
        uncertain = group.problems[ProblemCode.UNCERTAIN_MATCH] ?: 0,
        total = filesTotal,
        isOneSeason = sections.singleOrNull()?.let { it.isOneSeason && it.filesTotal == filesTotal } == true,
    )

private fun ProblemSectionView.actionFiles(folderName: String) =
    ActionFiles(
        section = key,
        name = "$folderName · $name",
        withProblem = files,
        unfinished = unfinished,
        uncertain = problems[ProblemCode.UNCERTAIN_MATCH] ?: 0,
        total = filesTotal,
        isOneSeason = isOneSeason,
    )

/** A show or folder in Needs attention, with its seasons and what can be done for all of its files. */
@Composable
fun ProblemFolderScreen(directoryId: DirectoryId) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val pager = rememberActivityPager<ProblemGroupDetailView, Unit>("problem-folder", directoryId) {
        CursorPage(listOf(client.activity.problemGroup(directoryId)), null)
    }
    val page by pager.state.collectAsState()
    var question by remember(directoryId) { mutableStateOf<Pair<FolderAction, ActionFiles>?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Button({
        classes("as-back-btn")
        onClick { router.navigate(filesAddress()) }
    }) {
        BiIcon("bi-chevron-left")
        Text(OverviewPage.FILES.title)
    }
    val detail = page.items.firstOrNull()
    if (detail == null) {
        if (!page.failed) ItemLoading()
        PageControls(pager, page, showLoading = false)
        return
    }
    val group = detail.group
    var rename by remember(directoryId) { mutableStateOf(false) }
    if (rename) {
        val browser = rememberRenameBrowser(
            client,
            RenameScope(group.libraryId, directoryId),
            unmatched = true,
        ) { rename = false }
        RenameDialog(browser)
    }

    fun ask(
        action: FolderAction,
        files: ActionFiles,
    ) {
        error = null
        question = action to files
    }

    fun change(
        done: (files: Int) -> String,
        request: suspend () -> ProblemGroupResult,
    ) {
        scope.runRequest(
            onBusy = { isBusy = it },
            onError = { error = it },
        ) {
            val result = request()
            question = null
            val viewActivity = ToastAction("View activity", ACTIVITY_PAGE)
            toaster.show(done(result.files), ToastLevel.Info, result.skippedLabel(), viewActivity)
            client.activityStore.invalidate(group.libraryId)
        }
    }

    Div({ classes("as-problem-folder-header") }) {
        ProblemFolderPoster(group)
        Div({ classes("as-problem-folder-text") }) {
            H1({ classes("as-screen-title") }) { Text(group.name) }
            Div({ classes("as-item-hint") }) { Text("${group.title.describe()} · ${group.libraryName}") }
            Div({ classes("as-item-hint") }) { Text(detail.path) }
            if (group.mediaKind == MediaKind.MOVIE || group.mediaKind == MediaKind.TV) {
                FooterButton("Improve match") { rename = true }
            }
        }
    }
    if (group.files == 0) {
        EmptyState("bi-check-circle", "No files need attention", "All files in this folder are ready.")
        return
    }
    P({ classes("as-item-guidance") }) {
        Text("${count(group.files, "file")} of ${detail.filesTotal} need attention: ${group.describeProblems()}")
    }
    if (group.processing > 0) {
        P({
            classes("as-item-hint")
            attr("role", "status")
        }) { Text("Processing ${count(group.processing, "file")}…") }
    }
    FolderActions(group.mediaKind, detail.allFiles(), hasPrimary = true, ::ask)
    detail.sections.forEach { section ->
        key(section.key) {
            Div({ classes("as-library-entry", "as-problem-section") }) {
                Disclosure("${section.name} · ${section.files} of ${count(section.filesTotal, "file")}") {
                    Section(directoryId, group, section, ::ask)
                }
            }
        }
    }
    PageControls(pager, page, showLoading = false)

    val (action, files) = question ?: return
    val onClose = { question = null }
    when (action) {
        FolderAction.Match -> {
            MatchDialog(directoryId, group, files, isBusy, error, onClose) { match, title ->
                change({ "Matching ${count(it, "file")} with $title" }) { client.activity.matchProblemGroup(directoryId, match) }
            }
        }

        FolderAction.Retry -> {
            QuestionDialog(
                title = "Try again?",
                body = "${count(files.unfinished, "file")} in ${files.name} will be processed again.",
                confirm = "Try again",
                isBusy = isBusy,
                error = error,
                onClose = onClose,
            ) {
                change({ "Processing ${count(it, "file")} again" }) { client.activity.retryProblemGroup(directoryId, files.section) }
            }
        }

        FolderAction.Keep -> {
            QuestionDialog(
                title = "Keep matches?",
                body = "${count(files.uncertain, "file")} in ${files.name} will keep the current title.",
                confirm = "Keep matches",
                isBusy = isBusy,
                error = error,
                onClose = onClose,
            ) {
                change({ "Kept the matches of ${count(it, "file")}" }) {
                    client.activity.keepProblemGroupMatches(directoryId, files.section)
                }
            }
        }
    }
}

private fun CoroutineScope.runRequest(
    onBusy: (Boolean) -> Unit,
    onError: (String?) -> Unit,
    request: suspend () -> Unit,
) {
    launch {
        onBusy(true)
        onError(null)
        try {
            request()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            onError("Couldn't complete the request. Try again.")
        } finally {
            onBusy(false)
        }
    }
}

@Composable
private fun FolderActions(
    kind: MediaKind,
    files: ActionFiles,
    hasPrimary: Boolean,
    onAsk: (FolderAction, ActionFiles) -> Unit,
) {
    // The buttons of all seasons are called the same.
    val context = files.name.takeIf { files.section != null }
    Div({ classes("as-item-actions") }) {
        if (kind == MediaKind.TV || kind == MediaKind.MOVIE) {
            ActionButton("bi-search", if (kind == MediaKind.TV) "Choose show" else "Choose movie", context, hasPrimary) {
                onAsk(FolderAction.Match, files)
            }
        }
        if (files.uncertain > 0) ActionButton("bi-check2", "Keep matches", context) { onAsk(FolderAction.Keep, files) }
        if (files.unfinished > 0) ActionButton("bi-arrow-clockwise", "Try again", context) { onAsk(FolderAction.Retry, files) }
    }
}

@Composable
private fun ActionButton(
    icon: String,
    label: String,
    context: String?,
    isPrimary: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        if (isPrimary) classes("as-item-primary-action")
        type(ButtonType.Button)
        if (context != null) attr("aria-label", "$label: $context")
        onClick { onClick() }
    }) {
        BiIcon(icon)
        Text(label)
    }
}

@Composable
private fun Section(
    directoryId: DirectoryId,
    group: ProblemGroupView,
    section: ProblemSectionView,
    onAsk: (FolderAction, ActionFiles) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val pager = rememberActivityPager<ProblemFileView, Unit>("problem-files", directoryId, section.key) {
        CursorPage(client.activity.problemGroupFiles(directoryId, section.key), null)
    }
    val page by pager.state.collectAsState()
    var shown by remember { mutableStateOf(FILES_SHOWN) }
    var chosen by remember { mutableStateOf<ProblemFileView?>(null) }

    P({ classes("as-item-hint") }) {
        Text(
            section.problems.entries
                .sortedByDescending { it.value }
                .joinToString(" · ") { (code, count) -> code.filesLabel(count) },
        )
    }
    FolderActions(group.mediaKind, section.actionFiles(group.name), hasPrimary = false, onAsk)
    Ul({ classes("list-unstyled", "as-problem-files") }) {
        page.items.take(shown).forEach { file ->
            key(file.mediaLinkId) {
                FileEntry(directoryId, file, onChooseEpisode = if (group.mediaKind == MediaKind.TV) ({ chosen = file }) else null)
            }
        }
    }
    if (page.items.size > shown) {
        Button({
            classes("as-btn-secondary")
            type(ButtonType.Button)
            onClick { shown += FILES_SHOWN }
        }) { Text("Show more files") }
    }
    PageControls(pager, page)
    chosen?.let { file ->
        EpisodePickerDialog(
            file = file.mediaLinkId,
            fileName = file.fileName,
            onDone = { client.activityStore.invalidate(group.libraryId) },
            onClose = { chosen = null },
        )
    }
}

@Composable
private fun FileEntry(
    directoryId: DirectoryId,
    file: ProblemFileView,
    onChooseEpisode: (() -> Unit)?,
) {
    val onDownload = rememberFileDownload().takeUnless { file.isDisc }
    Li {
        LinkedText(fileAddress(file.mediaLinkId, from = "problems/${directoryId.value}")) { Text(file.fileName) }
        Div({ classes("as-item-hint") }) {
            Text(file.details())
        }
        if (onChooseEpisode != null && !file.isProcessing) {
            Button({
                classes("as-problem-file-action")
                type(ButtonType.Button)
                attr("aria-label", "Choose episode: ${file.fileName}")
                onClick { onChooseEpisode() }
            }) { Text("Choose episode") }
        }
        onDownload?.let { download ->
            Button({
                classes("as-problem-file-action")
                type(ButtonType.Button)
                attr("aria-label", "Download ${file.fileName}")
                onClick { download(file.mediaLinkId) }
            }) { Text(DOWNLOAD_FILE) }
        }
    }
}

@Composable
private fun QuestionDialog(
    title: String,
    body: String,
    confirm: String,
    isBusy: Boolean,
    error: String?,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(title, onClose) {
        P { Text(body) }
        error?.let { DialogError(it) }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                if (isBusy) disabled()
                onClick { onConfirm() }
            }) { Text(confirm) }
        }
    }
}

/** First the title is searched, then it says which files get it. */
@Composable
private fun MatchDialog(
    directoryId: DirectoryId,
    group: ProblemGroupView,
    files: ActionFiles,
    isBusy: Boolean,
    error: String?,
    onClose: () -> Unit,
    onMatch: (match: ProblemGroupMatchBody, title: String) -> Unit,
) {
    val isShow = group.mediaKind == MediaKind.TV
    var chosen by remember { mutableStateOf<ItemMatchCandidate?>(null) }
    var query by remember { mutableStateOf(group.name.replace(YEAR_AND_TAGS, "").ifBlank { group.name }) }
    var candidates by remember { mutableStateOf<List<ItemMatchCandidate>?>(null) }
    val title = chosen
    Dialog(if (isShow) "Choose show" else "Choose movie", onClose) {
        if (title == null) {
            TitleSearch(directoryId, isShow, query, { query = it }, candidates, { candidates = it }) { chosen = it }
        } else {
            ChosenTitle(title, files, isShow, isBusy, error, onBack = { chosen = null }) { onMatch(it, title.title) }
        }
    }
}

@Composable
private fun TitleSearch(
    directoryId: DirectoryId,
    isShow: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    candidates: List<ItemMatchCandidate>?,
    onFound: (List<ItemMatchCandidate>) -> Unit,
    onChoose: (ItemMatchCandidate) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var isSearching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Div({ classes("as-match-search") }) {
        Form(attrs = {
            classes("as-match-query")
            onSubmit {
                it.preventDefault()
                if (!isSearching && query.isNotBlank()) {
                    scope.runRequest({ isSearching = it }, { error = it }) {
                        onFound(client.activity.problemGroupMatches(directoryId, query))
                    }
                }
            }
        }) {
            Div {
                Label(null) {
                    Text(if (isShow) "Name of the show" else "Name of the movie")
                    TextInput(query) {
                        placeholder("Search titles…")
                        onInput { onQueryChange(it.value) }
                    }
                }
            }
            Button({
                type(ButtonType.Submit)
                if (isSearching || query.isBlank()) disabled()
            }) { Text("Search") }
        }
        error?.let { DialogError(it) }
        Div({
            classes("as-match-results")
            attr("aria-busy", isSearching.toString())
            attr("aria-live", "polite")
        }) {
            if (candidates?.isEmpty() == true && !isSearching) {
                P({ classes("as-match-empty") }) { Text("No matches found. Check the spelling or try another title.") }
            }
            candidates.orEmpty().forEach { candidate -> MatchCandidate(candidate, isEnabled = !isSearching) { onChoose(candidate) } }
        }
    }
}

@Composable
private fun ChosenTitle(
    title: ItemMatchCandidate,
    files: ActionFiles,
    isShow: Boolean,
    isBusy: Boolean,
    error: String?,
    onBack: () -> Unit,
    onMatch: (ProblemGroupMatchBody) -> Unit,
) {
    val others = files.total - files.withProblem
    var includesOthers by remember { mutableStateOf(false) }
    var season by remember { mutableStateOf("") }
    val changed = if (includesOthers) files.total else files.withProblem
    val seasonNumber = season.toIntOrNull()
    P {
        val name = title.title + title.year?.let { " ($it)" }.orEmpty()
        Text("${count(changed, "file")} in ${files.name} will be matched with $name.")
    }
    if (isShow && files.isOneSeason) {
        Label(null, { classes("as-dialog-field") }) {
            Text("Season of this show (optional)")
            Input(InputType.Number) {
                classes("form-control")
                min("0")
                value(season)
                onInput { season = it.value?.toString().orEmpty() }
            }
        }
        P({ classes("as-setting-hint", "mt-2") }) { Text("Enter it when this show counts its seasons differently than your files.") }
    }
    if (others > 0) {
        Label(null, { classes("d-flex", "gap-2") }) {
            CheckboxInput(checked = includesOthers) {
                classes("form-check-input")
                onChange { includesOthers = it.value }
            }
            Text("Also change ${count(others, "file")} without a problem")
        }
    }
    P({ classes("as-setting-hint", "mt-2") }) {
        Text(
            when {
                !isShow -> "All of them become versions of this movie."
                files.isOneSeason -> "Files without a matching episode stay in this list."
                else -> "Files without a matching episode stay in this list. You can also choose a show for a single season."
            },
        )
    }
    error?.let { DialogError(it) }
    Div({ classes("as-dialog-actions") }) {
        Button({
            classes("as-btn-secondary")
            type(ButtonType.Button)
            onClick { onBack() }
        }) { Text("Back") }
        Button({
            classes("as-btn-primary")
            type(ButtonType.Button)
            if (isBusy || (season.isNotBlank() && (seasonNumber == null || seasonNumber < 0))) disabled()
            onClick {
                val remoteId = title.remoteId + seasonNumber?.let { "-$it" }.orEmpty()
                onMatch(ProblemGroupMatchBody(remoteId, files.section, includesOthers))
            }
        }) { Text("Change ${count(changed, "file")}") }
    }
}

@Composable
internal fun MatchCandidate(
    candidate: ItemMatchCandidate,
    isEnabled: Boolean,
    onChoose: () -> Unit,
) {
    Button({
        classes("as-match-candidate")
        type(ButtonType.Button)
        attr("aria-label", "Select ${candidate.title}" + candidate.year?.let { " ($it)" }.orEmpty())
        if (!isEnabled) disabled()
        onClick { onChoose() }
    }) {
        MatchPoster(candidate.posterUrl)
        Span({ classes("as-match-copy") }) {
            Span({ classes("as-match-title") }) { Text(candidate.title) }
            Span({ classes("as-match-meta") }) {
                Text(listOfNotNull(if (candidate.mediaKind == MediaKind.TV) "Show" else "Movie", candidate.year).joinToString(" · "))
            }
            Span({ classes("as-match-overview") }) {
                Text(candidate.overview?.takeIf { it.isNotBlank() } ?: "No summary available.")
            }
        }
        BiIcon("bi-chevron-right")
    }
}
