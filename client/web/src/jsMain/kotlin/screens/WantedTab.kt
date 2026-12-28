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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.focusPage
import anystream.components.media.canPlay
import anystream.components.media.describeVersion
import anystream.components.settings.QuestionFrame
import anystream.components.settings.focusInPlace
import anystream.components.settings.hasLostFocus
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.WantedKey
import anystream.presentation.releases.AutomationModel
import anystream.presentation.releases.AutomationPause
import anystream.presentation.releases.WantedAction
import anystream.presentation.releases.WantedItemModel
import anystream.presentation.releases.WantedListModel
import anystream.presentation.releases.WantedListPresenter
import anystream.presentation.releases.WantedListProps
import anystream.presentation.server.AutomationNotice
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.availabilityText
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.name
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.RadioInput
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.seconds

/** What is worth a button. Everything else is in the menu of the row. */
private val BUTTONS = setOf(WantedAction.DOWNLOAD, WantedAction.REJECT, WantedAction.DOWNLOAD_AGAIN, WantedAction.CHOOSE_FILE)

/** Later, it has nothing to do with what was pressed. */
private val FOCUS_WAIT = 10.seconds

/** The movies that the server looks for, and what a person can do about them. */
@Composable
internal fun WantedTab(
    canConfigure: Boolean,
    onAdded: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { WantedListPresenter(client) }.model(WantedListProps)
    ShowFeedback(model.feedback)
    var changed by remember { mutableStateOf<ChangedRow?>(null) }
    // Before the list, which can become empty while one of them is open.
    val dialogs = rememberWantedDialogs(
        canConfigure = canConfigure,
        onAdded = onAdded,
        onRun = { item ->
            changed = ChangedRow(
                item.key,
                model.items
                    .orEmpty()
                    .indexOfFirst { it.key == item.key }
                    .coerceAtLeast(0),
            )
        },
    )
    if (model.filters.size > 1) {
        Div({ classes("as-wanted-filters") }) {
            Chips("Show") {
                model.filters.forEach { filter ->
                    key(filter.state) { ChoiceChip("${filter.label} ${filter.count}", filter.isSelected, filter.onSelect) }
                }
            }
        }
    }
    var list by remember { mutableStateOf<HTMLElement?>(null) }
    WantedMovies(model, dialogs) { list = it }

    // The button that was pressed is gone with its row, or can't be used for a moment. The row can also go later.
    val items = model.items
    LaunchedEffect(changed, items) {
        val row = changed ?: return@LaunchedEffect
        val index = items?.indexOfFirst { it.key == row.key } ?: return@LaunchedEffect
        if (!hasLostFocus || items.getOrNull(index)?.isBusy == true) return@LaunchedEffect
        val rows = list?.takeIf { items.isNotEmpty() }?.children
        val next = rows?.item(if (index >= 0) index else minOf(row.index, items.lastIndex))
        if (next == null) focusPage() else next.unsafeCast<HTMLElement>().focusInPlace()
    }
    LaunchedEffect(changed) {
        delay(FOCUS_WAIT)
        changed = null
    }
}

/** Where something was done, so that the next row can get the focus. */
private class ChangedRow(
    val key: WantedKey,
    val index: Int,
)

@Composable
private fun WantedMovies(
    model: WantedListModel,
    dialogs: WantedDialogs,
    onList: (HTMLElement?) -> Unit,
) {
    val items = model.items
    if (items == null) {
        if (model.hasFailed) ErrorState("Couldn't load the wanted movies", onRetry = model.onRetry) else LoadingText()
        return
    }
    if (items.isEmpty()) {
        EmptyState("bi-check-circle", "Nothing here")
        return
    }
    Ul({
        classes("list-unstyled")
        attr("aria-label", "Wanted movies")
        ref {
            onList(it)
            onDispose { onList(null) }
        }
    }) {
        items.forEach { item -> key(item.key.versionId.value, item.metadataId.value) { WantedRow(item) { dialogs.run(item, it) } } }
    }
    if (model.hasFailed) {
        ErrorBar("Couldn't update the list.", model.onRetry)
    } else if (model.hasMore) {
        Button({
            classes("as-btn-secondary")
            type(ButtonType.Button)
            if (model.isLoading) disabled()
            onClick { model.onLoadMore() }
        }) { Text("Show more") }
    }
}

@Composable
private fun WantedRow(
    item: WantedItemModel,
    onAction: (WantedAction) -> Unit,
) {
    Li({
        classes("as-setting-row", "as-download", "is-title")
        attr("tabindex", "-1")
    }) {
        DownloadPoster(item.metadataId, item.title)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) {
                CardLink("/media/${item.metadataId}", { classes("as-download-title") }) { Text(item.title) }
                item.year?.let { Span({ classes("as-wanted-year") }) { Text(it.toString()) } }
            }
            Div({ classes("as-setting-hint") }) { Text(item.details.joinToString(" · ")) }
            item.status.suggestion?.let { Div({ classes("as-download-release") }) { Text(it.releaseTitle) } }
        }
        // Something is there already, so looking at it is the next step.
        val buttons = item.actions.filterIndexed { index, action ->
            action in BUTTONS || (index == 0 && action == WantedAction.SHOW_RELEASES)
        }
        if (buttons.isNotEmpty()) {
            Div({ classes("as-download-action", "as-wanted-actions") }) {
                buttons.forEach { action ->
                    SettingsButton(action.label, "${action.label}: ${item.title}", !item.isBusy) { onAction(action) }
                }
            }
        }
        Div({ classes("as-setting-actions") }) {
            OverflowMenu(item.menu(item.actions - buttons.toSet(), onAction), label = "More for ${item.title}", tooltip = "More")
        }
    }
}

private fun WantedItemModel.menu(
    shown: List<WantedAction>,
    onAction: (WantedAction) -> Unit,
): List<List<ContextMenuItem>> {
    val (ending, others) = shown.partition { it == WantedAction.STOP_MONITORING }
    return listOf(others, ending).map { actions ->
        actions.map { ContextMenuItem.action(it.label, icon = it.icon, disabled = isBusy) { onAction(it) } }
    }
}

internal val WantedAction.icon: String
    get() = when (this) {
        WantedAction.DOWNLOAD, WantedAction.DOWNLOAD_AGAIN -> "bi-download"
        WantedAction.REJECT -> "bi-x-circle"
        WantedAction.CHOOSE_FILE -> "bi-file-earmark-play"
        WantedAction.SEARCH, WantedAction.SEARCH_EARLY -> "bi-arrow-repeat"
        WantedAction.SHOW_RELEASES -> "bi-search"
        WantedAction.STOP_MONITORING -> "bi-eye-slash"
        WantedAction.MONITOR -> "bi-eye"
    }

/** Runs what the server does at once, and opens a dialog for everything else. */
internal class WantedDialogs(
    private val onRun: (WantedItemModel) -> Unit,
    private val onOpen: (WantedItemModel, WantedAction) -> Unit,
) {
    fun run(
        item: WantedItemModel,
        action: WantedAction,
    ) = when (action) {
        WantedAction.SEARCH_EARLY, WantedAction.CHOOSE_FILE, WantedAction.SHOW_RELEASES -> {
            onOpen(item, action)
        }

        else -> {
            onRun(item)
            item.run(action)
        }
    }
}

/**
 * @param onAdded when a release was chosen.
 * @param onRun when something is done with a movie.
 */
@Composable
internal fun rememberWantedDialogs(
    canConfigure: Boolean,
    onAdded: () -> Unit,
    onRun: (WantedItemModel) -> Unit = {},
): WantedDialogs {
    val currentOnRun by rememberUpdatedState(onRun)
    val toaster = LocalToaster.current
    var opened by remember { mutableStateOf<Pair<WantedItemModel, WantedAction>?>(null) }
    val close = { opened = null }
    opened?.let { (item, action) ->
        when (action) {
            WantedAction.SEARCH_EARLY -> {
                QuestionFrame(
                    title = "Search before the release?",
                    text = "${item.status.availabilityText()}. Releases that appear earlier are often recorded in a cinema or fake. " +
                        "The best release that is found is downloaded.",
                    confirm = "Search and download",
                    onConfirm = {
                        onRun(item)
                        item.run(action)
                        close()
                    },
                    onDismiss = close,
                )
            }

            WantedAction.CHOOSE_FILE -> {
                ChooseFileDialog(
                    title = item.title,
                    metadataId = item.metadataId,
                    onChoose = {
                        onRun(item)
                        item.chooseFile(it)
                        close()
                    },
                    onClose = close,
                )
            }

            else -> {
                ReleasesDialog(
                    title = DownloadTitle(MediaKind.MOVIE, item.title, item.metadataId, year = item.year),
                    canConfigure = canConfigure,
                    onAdded = {
                        close()
                        onRun(item)
                        toaster.showAdded(it)
                        onAdded()
                    },
                    onClose = close,
                )
            }
        }
    }
    return remember { WantedDialogs(onRun = { currentOnRun(it) }) { item, action -> opened = item to action } }
}

/** Which of several files is the one of a version. */
@Composable
private fun ChooseFileDialog(
    title: String,
    metadataId: MetadataId,
    onChoose: (MediaLinkId) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val loaded = rememberLoaded { client.library.lookupMedia(metadataId) }
    val files = loaded.value
        ?.mediaLinks
        .orEmpty()
        .filter { it.canPlay() }
    var chosen by remember { mutableStateOf<MediaLinkId?>(null) }
    Dialog("Choose a file for $title", onClose) {
        LoadingState(loaded, "Couldn't load the files.")
        files.forEach { file ->
            key(file.id.value) {
                Label(null, { classes("as-dialog-check") }) {
                    RadioInput(checked = file.id == chosen) {
                        classes("form-check-input")
                        name("wanted-file")
                        onChange { chosen = file.id }
                    }
                    Div({ classes("as-setting-text") }) {
                        Div { Text(file.describeVersion(emptyList())) }
                        file.filePath?.let { Div({ classes("as-download-release") }) { Text(it) } }
                    }
                }
            }
        }
        if (loaded.value != null) Div({ classes("as-setting-hint", "mt-3") }) { Text("The server doesn't replace this file by itself.") }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                if (chosen == null) disabled()
                onClick { chosen?.let(onChoose) }
            }) { Text("Choose") }
        }
    }
}

@Composable
internal fun ShowFeedback(feedback: ServerFeedback) {
    val toaster = LocalToaster.current
    LaunchedEffect(feedback.message) {
        val message = feedback.message ?: return@LaunchedEffect
        toaster.show(message, if (feedback.isError) ToastLevel.Error else ToastLevel.Info)
        feedback.onShown()
    }
}

/** What keeps the server from finding or downloading something, with the way to go on. */
@Composable
internal fun AutomationNotices(
    model: AutomationModel,
    notices: List<AutomationNotice> = model.notices,
) {
    notices.forEach { notice ->
        key(notice.text) {
            Div({
                classes("as-automation-notice")
                attr("role", "status")
            }) {
                BiIcon("bi-info-circle")
                Span { Text(notice.text) }
                notice.resumeLabel?.let { SettingsButton(it, isEnabled = !model.isSaving, onClick = model.onResume) }
            }
        }
    }
}

/** For the menu of the page. */
internal fun AutomationModel.menuItems(): List<ContextMenuItem> =
    if (canPause) {
        listOf(ContextMenuItem.header("Pause automatic downloads")) + AutomationPause.entries.map { pause ->
            ContextMenuItem.action(pause.label, icon = "bi-pause-circle", disabled = isSaving) { onPause(pause) }
        }
    } else {
        emptyList()
    }
