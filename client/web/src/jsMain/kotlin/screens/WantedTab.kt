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
import androidx.compose.runtime.mutableStateListOf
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
import anystream.components.IconButton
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
import anystream.models.api.AcquisitionInfo
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedKey
import anystream.presentation.releases.AutomationModel
import anystream.presentation.releases.AutomationPause
import anystream.presentation.releases.EpisodeMonitoringProps
import anystream.presentation.releases.WantedAction
import anystream.presentation.releases.WantedEpisodesPresenter
import anystream.presentation.releases.WantedEpisodesProps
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
import org.jetbrains.compose.web.css.FlexWrap
import org.jetbrains.compose.web.css.flexWrap
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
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

/** The movies and shows that the server looks for, and what a person can do about them. */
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
    val onRun = { item: WantedItemModel ->
        val index = model.items.orEmpty().indexOfFirst { it.key == item.key }
        changed = ChangedRow(item.key, index.coerceAtLeast(0))
    }
    val dialogs = rememberWantedDialogs(canConfigure, onAdded, onRun)
    if (model.filters.size > 1 || model.kinds.isNotEmpty()) {
        Div({ classes("as-wanted-filters") }) {
            if (model.kinds.isNotEmpty()) {
                Chips("Kind") { model.kinds.forEach { kind -> key(kind.label) { ChoiceChip(kind.label, kind.isSelected, kind.onSelect) } } }
            }
            if (model.filters.size > 1) {
                Chips("Show") {
                    model.filters.forEach { filter ->
                        key(filter.state) { ChoiceChip("${filter.label} ${filter.count}", filter.isSelected, filter.onSelect) }
                    }
                }
            }
        }
    }
    var list by remember { mutableStateOf<HTMLElement?>(null) }
    WantedTitles(
        model = model,
        onList = { list = it },
        onAction = dialogs::run,
        // The row of an episode can be gone afterwards, so the one of its show gets the focus.
        episodes = { show -> WantedEpisodes(show, model, canConfigure, onAdded, onRun = { onRun(show) }) },
    )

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
private fun WantedTitles(
    model: WantedListModel,
    onList: (HTMLElement?) -> Unit,
    onAction: (WantedItemModel, WantedAction) -> Unit,
    episodes: @Composable (show: WantedItemModel) -> Unit,
) {
    val items = model.items
    if (items == null) {
        if (model.hasFailed) ErrorState("Couldn't load the wanted titles", onRetry = model.onRetry) else LoadingText()
        return
    }
    if (items.isEmpty()) {
        EmptyState("bi-check-circle", "Nothing here")
        return
    }
    Ul({
        classes("list-unstyled")
        attr("aria-label", "Wanted titles")
        ref {
            onList(it)
            onDispose { onList(null) }
        }
    }) {
        items.forEach { item ->
            key(item.key.versionId.value, item.metadataId.value) {
                var isOpen by remember { mutableStateOf(false) }
                val toggle = if (item.isShow && item.counts.any { it.count > 0 }) RowToggle(isOpen) { isOpen = !isOpen } else null
                WantedRow(item, toggle, poster = item.rootId, onAction = { onAction(item, it) }) { episodes(item) }
            }
        }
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

/** The episodes of a show that something is to be said about, by season. */
@Composable
private fun WantedEpisodes(
    show: WantedItemModel,
    list: WantedListModel,
    canConfigure: Boolean,
    onAdded: () -> Unit,
    onRun: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { WantedEpisodesPresenter(client) }.model(
        WantedEpisodesProps(
            showId = show.metadataId,
            versionId = show.key.versionId,
            title = show.title,
            state = list.state,
            counts = show.counts,
            onChanged = list.onRefresh,
        ),
    )
    ShowFeedback(model.feedback)
    val dialogs = rememberWantedDialogs(canConfigure, onAdded, onRun = { onRun() })
    val seasons = model.seasons
    if (seasons == null) {
        if (model.hasFailed) ErrorBar("Couldn't load the episodes.", model.onRetry) else LoadingText()
        return
    }
    if (seasons.isEmpty()) {
        P({ classes("as-setting-hint", "mb-0") }) { Text("Nothing here") }
        return
    }
    Ul({
        classes("list-unstyled")
        attr("aria-label", "Wanted episodes of ${show.title}")
    }) {
        seasons.forEach { season ->
            key(season.number) {
                var isOpen by remember { mutableStateOf(false) }
                val all = season.all
                if (all != null) {
                    WantedRow(all, RowToggle(isOpen) { isOpen = !isOpen }, onAction = { dialogs.run(all, it) })
                }
                if (all == null || isOpen) {
                    season.episodes.forEach { episode ->
                        key(episode.metadataId.value) { WantedRow(episode, onAction = { dialogs.run(episode, it) }) }
                    }
                }
            }
        }
    }
    if (model.hasFailed) {
        ErrorBar("Couldn't load all episodes.", model.onRetry)
    } else if (model.hasMore) {
        Button({
            classes("as-btn-secondary")
            type(ButtonType.Button)
            if (model.isLoading) disabled()
            onClick { model.onLoadMore() }
        }) { Text("Show more episodes") }
    }
}

/** Shows what belongs to a row, below it. */
private class RowToggle(
    val isOpen: Boolean,
    val onChange: () -> Unit,
)

/**
 * @param poster null for the parts of a show, which are below it.
 * @param content in the row, when it's open.
 */
@Composable
private fun WantedRow(
    item: WantedItemModel,
    toggle: RowToggle? = null,
    poster: MetadataId? = null,
    onAction: (WantedAction) -> Unit,
    content: (@Composable () -> Unit)? = null,
) {
    Li({
        classes("as-setting-row", "as-download", "is-title")
        attr("tabindex", "-1")
        // Otherwise it's a single line.
        if (toggle != null && content != null) style { flexWrap(FlexWrap.Wrap) }
    }) {
        if (poster != null) DownloadPoster(poster, item.title)
        Div({
            classes("as-setting-text")
            // Its buttons stay next to it in narrow windows too.
            if (toggle != null) style { property("flex-basis", "0") }
        }) {
            Div({ classes("as-setting-label") }) {
                if (item.wholeSeason == null) {
                    CardLink("/media/${item.metadataId}", { classes("as-download-title") }) { Text(item.label) }
                } else {
                    Text(item.label)
                }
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
                    SettingsButton(item.label(action), "${item.label(action)}: ${item.title}", !item.isBusy) { onAction(action) }
                }
            }
        }
        Div({ classes("as-setting-actions") }) {
            toggle?.let {
                IconButton(
                    icon = if (it.isOpen) "bi-chevron-up" else "bi-chevron-down",
                    label = "Episodes of ${item.title}",
                    tooltip = if (it.isOpen) "Hide episodes" else "Show episodes",
                    attrs = { attr("aria-expanded", it.isOpen.toString()) },
                ) { _ -> it.onChange() }
            }
            OverflowMenu(item.menu(item.actions - buttons.toSet(), onAction), label = "More for ${item.title}", tooltip = "More")
        }
        if (toggle?.isOpen == true && content != null) {
            Div({
                style {
                    property("flex-basis", "100%")
                    property("order", "2")
                }
            }) { content() }
        }
    }
}

internal fun WantedItemModel.menu(
    shown: List<WantedAction>,
    onAction: (WantedAction) -> Unit,
): List<List<ContextMenuItem>> {
    val (ending, others) = shown.partition { it == WantedAction.STOP_MONITORING }
    return listOf(others, ending).map { actions ->
        actions.map { ContextMenuItem.action(label(it), icon = it.icon, disabled = isBusy) { onAction(it) } }
    }
}

internal val WantedAction.icon: String
    get() = when (this) {
        WantedAction.DOWNLOAD, WantedAction.DOWNLOAD_AGAIN -> "bi-download"
        WantedAction.REJECT -> "bi-x-circle"
        WantedAction.CHOOSE_FILE -> "bi-file-earmark-play"
        WantedAction.KEEP_FILE -> "bi-file-earmark-check"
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
    ) {
        val asksFirst = when (action) {
            WantedAction.SEARCH_EARLY, WantedAction.CHOOSE_FILE, WantedAction.SHOW_RELEASES -> true

            // Many at once, which nobody would download by accident.
            WantedAction.DOWNLOAD_AGAIN -> item.wholeSeason != null

            // What has aired already can be a lot.
            WantedAction.MONITOR -> item.kind == MediaKind.TV

            else -> false
        }
        if (asksFirst) {
            onOpen(item, action)
        } else {
            onRun(item)
            item.run(action)
        }
    }
}

/**
 * @param onAdded when a release was chosen, or when more is monitored.
 * @param onRun when something is done with a movie or episode.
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
    // Several can still be checking what is missing.
    val monitoring = remember { mutableStateListOf<WantedItemModel>() }
    monitoring.forEach { item ->
        val part = item.target.part ?: return@forEach
        key(part) {
            EpisodeMonitoringDialog(
                title = item.title,
                props = EpisodeMonitoringProps(part.showId, setOfNotNull(item.wholeSeason), part.episodeIds) {
                    monitoring.remove(item)
                    onRun(item)
                    toaster.show("${item.title} is monitored")
                    onAdded()
                },
                onClose = { monitoring.remove(item) },
            )
        }
    }
    opened?.let { (item, action) ->
        when (action) {
            WantedAction.SEARCH_EARLY -> {
                val isMovie = item.kind == MediaKind.MOVIE
                QuestionFrame(
                    title = if (isMovie) "Search before the release?" else "Search before it airs?",
                    text = "${item.status.availabilityText(kind = item.kind)}. Releases that appear earlier are often " +
                        "${if (isMovie) "recorded in a cinema or fake" else "fake"}. The best release that is found is downloaded.",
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

            WantedAction.DOWNLOAD_AGAIN -> {
                val number = item.counts.sumOf { it.count }
                QuestionFrame(
                    title = if (number == 1) "Download 1 deleted episode again?" else "Download $number deleted episodes again?",
                    text = "AnyStream searches for ${if (number == 1) "it" else "them"} now and downloads the best releases.",
                    confirm = "Search and download",
                    onConfirm = {
                        onRun(item)
                        item.run(action)
                        close()
                    },
                    onDismiss = close,
                )
            }

            else -> {
                val onReleaseAdded = { added: AcquisitionInfo ->
                    close()
                    onRun(item)
                    toaster.showAdded(added)
                    onAdded()
                }
                val season = item.wholeSeason
                if (season == null) {
                    val title = DownloadTitle(
                        kind = item.kind,
                        name = item.title,
                        metadataId = item.metadataId,
                        year = item.year,
                        rootId = item.rootId,
                        isPart = item.kind == MediaKind.TV,
                    )
                    ReleasesDialog(title, canConfigure = canConfigure, onAdded = onReleaseAdded, onClose = close)
                } else {
                    SeasonReleasesDialog(item, season, canConfigure, onReleaseAdded, close)
                }
            }
        }
    }
    return remember {
        WantedDialogs(onRun = { currentOnRun(it) }) { item, action ->
            if (action != WantedAction.MONITOR) {
                opened = item to action
            } else if (monitoring.none { it.target.part == item.target.part }) {
                monitoring += item
            }
        }
    }
}

/** The list of wanted episodes doesn't know the id of their season. */
@Composable
private fun SeasonReleasesDialog(
    item: WantedItemModel,
    season: Int,
    canConfigure: Boolean,
    onAdded: (AcquisitionInfo) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val show = rememberLoaded { client.library.lookupMedia(item.rootId) }
    val response = show.value
    if (response == null) {
        Dialog("Releases for ${item.title}", onClose) { LoadingState(show, "Couldn't load the season.") }
        return
    }
    val seasonId = (response as? TvShowResponse)?.seasons?.find { it.seasonNumber == season }?.id
    val title = remember(seasonId) {
        DownloadTitle(MediaKind.TV, item.title, seasonId ?: item.rootId, rootId = item.rootId, isPart = seasonId != null)
    }
    ReleasesDialog(title, canConfigure = canConfigure, onAdded = onAdded, onClose = onClose)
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
