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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.LocalToaster
import anystream.components.focusPage
import anystream.components.settings.hasLostFocus
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.TvSeason
import anystream.models.WantedState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.presentation.releases.SeasonActionsModel
import anystream.presentation.releases.ShowMonitoringProps
import anystream.presentation.releases.ShowNotice
import anystream.presentation.releases.ShowWantedModel
import anystream.presentation.releases.ShowWantedPresenter
import anystream.presentation.releases.ShowWantedProps
import anystream.presentation.releases.ShownEpisode
import anystream.presentation.releases.ShownSeason
import anystream.presentation.releases.VersionForm
import anystream.presentation.releases.WantedAction
import anystream.presentation.releases.WantedItemModel
import anystream.presentation.releases.WantedTitlePresenter
import anystream.presentation.releases.WantedTitleProps
import anystream.presentation.server.availabilityText
import anystream.presentation.server.goesOn
import anystream.presentation.server.shownProgress
import anystream.presentation.server.text
import anystream.screens.AddDownloadDialog
import anystream.screens.DownloadHistoryDialog
import anystream.screens.DownloadTitle
import anystream.screens.ReleasesDialog
import anystream.screens.ReleasesStart
import anystream.screens.ShowFeedback
import anystream.screens.ShowMonitoringDialog
import anystream.screens.VersionDialog
import anystream.screens.VersionsDialog
import anystream.screens.icon
import anystream.screens.menu
import anystream.screens.rememberWantedDialogs
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.showAdded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Duration.Companion.seconds

private val PROGRESS_INTERVAL = 15.seconds

/** The page has its own entry for the releases, and buttons for the others. */
private val MENU_ACTIONS = setOf(
    WantedAction.KEEP_FILE,
    WantedAction.SEARCH,
    WantedAction.SEARCH_EARLY,
    WantedAction.MONITOR,
    WantedAction.STOP_MONITORING,
)

/** Those next to the state. */
private val LINE_ACTIONS = setOf(WantedAction.DOWNLOAD, WantedAction.REJECT, WantedAction.DOWNLOAD_AGAIN, WantedAction.CHOOSE_FILE)

/** What gets the title, so nothing else is needed. */
private val MAIN_ACTIONS = setOf(WantedAction.DOWNLOAD, WantedAction.DOWNLOAD_AGAIN)

/** What is worth a line although there is something to play. */
private val SHOWN_WITH_FILE = setOf(WantedState.SUGGESTED, WantedState.WAITING, WantedState.FILE_UNCLEAR, WantedState.MANAGED_ELSEWHERE)

/** The line of the download says the same. */
private val SHOWN_BY_DOWNLOAD = setOf(WantedState.DOWNLOADING, WantedState.NEEDS_ATTENTION)

/** What is downloaded for the title of the page at the moment. The episodes of a season have their own. */
internal val MediaLookupResponse.acquisition: TitleAcquisition?
    get() = when (val response = this) {
        is MovieResponse -> response.acquisition
        is TvShowResponse -> response.acquisition
        is EpisodeResponse -> response.acquisition
        is SeasonResponse -> null
    }

/** For everybody, users who don't manage downloads only get the state and the date. */
internal val MediaLookupResponse.wantedStatus: WantedStatus?
    get() = when (val response = this) {
        is MovieResponse -> response.wanted
        is EpisodeResponse -> response.wanted
        is SeasonResponse, is TvShowResponse -> null
    }

/** What users who manage downloads can do for a title. */
internal class TitleDownloads(
    /** Null when no site can be searched for it. */
    val onShowReleases: (() -> Unit)?,
    /** Null when there is no download client, or no library for it. */
    val onAdd: (() -> Unit)?,
    /** Null as long as nothing was downloaded for it. */
    val onShowHistory: (() -> Unit)?,
    /** Null as long as nobody has decided what is wanted of the title. */
    val onChangeQuality: (() -> Unit)? = null,
    val onAddVersion: (() -> Unit)? = null,
    /** In place of the two above once there are several. */
    val onShowVersions: (() -> Unit)? = null,
    /** What the server does for a movie by itself, one for each version, or for an episode. */
    val wanted: List<WantedItemModel> = emptyList(),
    /** Null for a movie and an episode. */
    val show: ShowDownloads? = null,
    val onMonitor: (() -> Unit)? = null,
    val onWantedAction: (WantedItemModel, WantedAction) -> Unit = { _, _ -> },
) {
    /** What to do when there is no file yet. */
    val main: TitleDownloadAction?
        get() = wantedMain ?: when {
            onShowReleases != null -> TitleDownloadAction("Show releases", "search", onShowReleases)
            onAdd != null -> TitleDownloadAction("Add download", "download", onAdd)
            else -> null
        }

    /** Several versions have their own buttons. */
    private val wantedMain: TitleDownloadAction?
        get() {
            val item = wanted.singleOrNull() ?: return null
            val action = item.actions.firstOrNull { it in MAIN_ACTIONS } ?: return null
            return TitleDownloadAction(action.label, "download", { onWantedAction(item, action) }, action, isEnabled = !item.isBusy)
        }

    /** @param shown what the page has a button for. */
    fun menuItems(shown: TitleDownloadAction?): List<ContextMenuItem> =
        listOfNotNull(
            onShowReleases?.takeIf { it != shown?.onClick }?.let {
                ContextMenuItem.action("Show releases", icon = "bi-search", onClick = it)
            },
            onAdd?.takeIf { it != shown?.onClick }?.let { ContextMenuItem.action("Add download", icon = "bi-download", onClick = it) },
            *wantedItems().toTypedArray(),
            onShowHistory?.let { ContextMenuItem.action("Download history", icon = "bi-clock-history", onClick = it) },
            onChangeQuality?.let { ContextMenuItem.action("Change quality", icon = "bi-badge-hd", onClick = it) },
            onAddVersion?.let { ContextMenuItem.action("Add another version", icon = "bi-plus-square", onClick = it) },
            onShowVersions?.let { ContextMenuItem.action("Wanted versions", icon = "bi-collection", onClick = it) },
        )

    /** Several versions are changed in their list. */
    private fun wantedItems(): List<ContextMenuItem> {
        val item = wanted.singleOrNull()
        val actions = item?.actions.orEmpty().filter { it in MENU_ACTIONS }.map { action ->
            ContextMenuItem.action(action.label, icon = action.icon, disabled = item?.isBusy == true) {
                item?.let { onWantedAction(it, action) }
            }
        }
        return actions + listOfNotNull(
            onMonitor?.let { ContextMenuItem.action(WantedAction.MONITOR.label, icon = WantedAction.MONITOR.icon, onClick = it) },
        ) + show?.menuItems.orEmpty()
    }

    /** Nothing when the season can't be changed. */
    fun seasonMenu(seasonId: MetadataId): List<List<ContextMenuItem>> =
        show
            ?.season
            ?.item
            ?.takeIf { it.metadataId == seasonId }
            ?.partMenu()
            .orEmpty()

    fun episodeMenu(episodeId: MetadataId): List<List<ContextMenuItem>> =
        show
            ?.episodes
            ?.get(episodeId)
            ?.partMenu()
            .orEmpty()

    private fun WantedItemModel.partMenu(): List<List<ContextMenuItem>> =
        menu(actions.filter { it != WantedAction.SHOW_RELEASES || onShowReleases != null }) { onWantedAction(this, it) }
}

/** What the server does for a show by itself. */
internal class ShowDownloads(
    /** On the page of the show. */
    val lines: List<WantedLine>,
    val menuItems: List<ContextMenuItem>,
    val season: SeasonActionsModel?,
    val episodes: Map<MetadataId, WantedItemModel>,
)

/** What is said about a wanted title, and what can be done about it. */
internal class WantedLine(
    val key: String,
    val text: String,
    /** Null for a show. */
    val item: WantedItemModel? = null,
    /** Without [item]. */
    val button: String? = null,
    val isEnabled: Boolean = true,
    val onClick: () -> Unit = {},
)

internal class TitleDownloadAction(
    val label: String,
    val icon: String,
    val onClick: () -> Unit,
    /** Null for what isn't about a wanted version. */
    val action: WantedAction? = null,
    val isEnabled: Boolean = true,
)

/** Shows the dialogs of the returned actions, and calls [onChanged] when the state of a download is different. */
@Composable
internal fun rememberTitleDownloads(
    details: MediaDetails,
    isActive: Boolean,
    /** Whose releases are shown first on the page of a show. */
    seasonId: MetadataId?,
    /** The one whose episodes are on the page. */
    season: SeasonResponse?,
    onChanged: () -> Unit,
): TitleDownloads {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canDownload = Permission.check(Permission.ManageTorrents, permissions.orEmpty())
    val currentOnChanged by rememberUpdatedState(onChanged)
    LaunchedEffect(isActive) {
        while (isActive) {
            delay(PROGRESS_INTERVAL)
            currentOnChanged()
        }
    }
    val id = details.item.mediaId
    val kind = if (details.response is MovieResponse) MediaKind.MOVIE else MediaKind.TV
    var canAdd by remember(id) { mutableStateOf(false) }
    var hasHistory by remember(id) { mutableStateOf(false) }
    var changes by remember { mutableStateOf(0) }
    LaunchedEffect(client, canDownload) {
        if (!canDownload) return@LaunchedEffect
        // The first one only says that it listens.
        client.acquisitions.changes.drop(1).collect {
            changes++
            currentOnChanged()
        }
    }
    var hasSites by remember(id) { mutableStateOf(false) }
    var wanted by remember(id) { mutableStateOf<WantedTitleInfo?>(null) }
    LaunchedEffect(id, canDownload) {
        val isPossible = canDownload && client.canDownload(kind)
        // Together, or the button would get another name after a moment.
        hasSites = isPossible && client.hasSites()
        canAdd = isPossible
    }

    suspend fun loadWanted() {
        try {
            wanted = client.acquisitions.getWanted(details.rootId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Then it can't be changed here.
        }
    }
    LaunchedEffect(id, canDownload, changes) {
        if (canDownload) loadWanted()
    }
    LaunchedEffect(id, canDownload, changes) {
        if (!canDownload) return@LaunchedEffect
        try {
            hasHistory = client.acquisitions
                .getHistory(id)
                .events
                .isNotEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Then there is no entry for it.
        }
    }
    // The button for it goes away once something is downloaded.
    var movesFocus by remember(id) { mutableStateOf(false) }
    val isDownloading = details.response.acquisition?.goesOn == true
    LaunchedEffect(movesFocus, isDownloading) {
        if (!movesFocus || !isDownloading) return@LaunchedEffect
        movesFocus = false
        if (hasLostFocus) focusPage()
    }
    var isAdding by remember(id) { mutableStateOf(false) }
    var isHistoryShown by remember(id) { mutableStateOf(false) }
    if (isAdding) {
        AddDownloadDialog(
            title = remember(id) { details.toDownloadTitle() },
            canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty()),
            onAdded = { added ->
                isAdding = false
                movesFocus = true
                toaster.showAdded(added)
                currentOnChanged()
            },
            onClose = { isAdding = false },
        )
    }
    if (isHistoryShown) DownloadHistoryDialog(details.title, id) { isHistoryShown = false }
    var isChoosing by remember(id) { mutableStateOf(false) }
    if (isChoosing) {
        ReleasesDialog(
            title = remember(id) { details.toDownloadTitle() },
            start = remember(id) { ReleasesStart(seasonId.takeIf { details.response is TvShowResponse }) },
            canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty()),
            onAdded = { added ->
                isChoosing = false
                movesFocus = true
                toaster.showAdded(added)
                currentOnChanged()
            },
            onClose = { isChoosing = false },
        )
    }
    var form by remember(id) { mutableStateOf<VersionForm?>(null) }
    form?.let { shown ->
        VersionDialog(
            heading = if (shown is VersionForm.Change) "Change quality" else "Add another version",
            confirmLabel = if (shown is VersionForm.Change) "Save" else "Add",
            form = shown,
            onSaved = {
                form = null
                wanted = it
                toaster.show(if (shown is VersionForm.Change) "Saved" else "Version added")
            },
            onClose = { form = null },
        )
    }
    var areVersionsShown by remember(id) { mutableStateOf(false) }
    // The parts of a show have what the show has, which is changed on its page.
    val known = wanted?.takeIf { it.versions.isNotEmpty() && id == details.rootId }
    if (areVersionsShown && known != null) {
        VersionsDialog(details.title, kind, known, onChanged = { wanted = it }, onClose = { areVersionsShown = false })
    }
    val single = known?.versions?.singleOrNull()
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val dialogs = rememberWantedDialogs(
        canConfigure = canConfigure,
        onAdded = {
            changes++
            currentOnChanged()
        },
    )
    val watched = remember(client) { WantedTitlePresenter(client) }.model(
        WantedTitleProps(details.title, wanted.takeIf { kind == MediaKind.MOVIE }) {
            loadWanted()
            currentOnChanged()
        },
    )
    ShowFeedback(watched.feedback)
    val parts = rememberShowWanted(details, wanted.takeIf { kind == MediaKind.TV }, season) {
        loadWanted()
        currentOnChanged()
    }
    ShowFeedback(parts.feedback)
    val scope = rememberCoroutineScope()
    var monitoring by remember(id) { mutableStateOf<ShownMonitoring?>(null) }
    monitoring?.let { shown ->
        ShowMonitoringDialog(
            title = details.showName,
            props = ShowMonitoringProps(details.rootId, shown.wanted, details.allSeasons, shown.season) {
                monitoring = null
                toaster.show("Saved")
                scope.launch {
                    loadWanted()
                    currentOnChanged()
                }
            },
            onClose = { monitoring = null },
        )
    }
    val onMonitorShow = { number: Int? -> monitoring = ShownMonitoring(wanted, number) }
    val onAdd = remember(id) { { isAdding = true } }
    val onShowReleases = remember(id) { { isChoosing = true } }
    return TitleDownloads(
        onShowReleases = onShowReleases.takeIf { hasSites },
        onAdd = onAdd.takeIf { canAdd },
        onShowHistory = { isHistoryShown = true }.takeIf { hasHistory },
        onChangeQuality = single?.let { version -> { form = VersionForm.Change(kind, known, version) } },
        onAddVersion = single?.let { { form = VersionForm.NewVersion(kind, known) } },
        onShowVersions = { areVersionsShown = true }.takeIf { known != null && single == null },
        wanted = watched.versions + listOfNotNull(parts.episodes[id]),
        show = if (kind == MediaKind.TV) parts.toDownloads(isShowPage = id == details.rootId, onMonitorShow) else null,
        onMonitor = watched.onMonitor,
        onWantedAction = { item, action ->
            // A season alone would change nothing as long as the show is off.
            if (action == WantedAction.MONITOR && item.wholeSeason != null && !parts.isMonitored) {
                onMonitorShow(item.wholeSeason)
            } else {
                dialogs.run(item, action)
            }
        },
    )
}

private class ShownMonitoring(
    val wanted: WantedTitleInfo?,
    /** The one that a person wants to monitor, null for the whole show. */
    val season: Int?,
)

private val MediaDetails.showName: String
    get() = when (val response = response) {
        is SeasonResponse -> response.show.name
        is EpisodeResponse -> response.show.name
        is MovieResponse, is TvShowResponse -> title
    }

/** The page of a season only knows this one. */
private val MediaDetails.allSeasons: List<TvSeason>
    get() = when (val response = response) {
        is TvShowResponse -> response.seasons
        is SeasonResponse -> listOf(response.season)
        is MovieResponse, is EpisodeResponse -> emptyList()
    }

@Composable
private fun rememberShowWanted(
    details: MediaDetails,
    wanted: WantedTitleInfo?,
    season: SeasonResponse?,
    onChanged: suspend () -> Unit,
): ShowWantedModel {
    val client = LocalAnyStreamClient.current
    val response = details.response
    val episodes = remember(response, season) {
        if (response is EpisodeResponse) {
            val episode = response.episode
            val file = response.mediaLinks.firstOrNull { it.canPlay() }?.id
            listOf(ShownEpisode(episode.id, episode.seasonNumber, episode.number, response.wanted, file))
        } else {
            season?.episodes.orEmpty().map { episode ->
                val file = season?.mediaLinkMap?.get(episode.id)?.takeIf { it.canPlay() }
                ShownEpisode(episode.id, episode.seasonNumber, episode.number, season?.wanted?.episodes?.get(episode.id), file?.id)
            }
        }
    }
    return remember(client) { ShowWantedPresenter(client) }.model(
        ShowWantedProps(
            showId = details.rootId,
            title = details.showName,
            wanted = wanted,
            show = (response as? TvShowResponse)?.wanted,
            season = season?.run { ShownSeason(this.season.id, this.season.seasonNumber, this.wanted) },
            episodes = episodes,
            onChanged = onChanged,
        ),
    )
}

private fun ShowWantedModel.toDownloads(
    isShowPage: Boolean,
    onMonitorShow: (season: Int?) -> Unit,
): ShowDownloads {
    val state = WantedLine("show", details.joinToString(" · ")).takeIf { details.isNotEmpty() && (isMonitored || !canChange) }
    val decisions = notices.map { notice ->
        WantedLine(notice.name, notice.text, button = notice.action, isEnabled = !isBusy) {
            when (notice) {
                ShowNotice.OTHER_ORDER -> onMonitorShow(null)
                ShowNotice.NAMESAKE -> onAcceptName()
            }
        }
    }
    val choice = if (isMonitored) "Monitored episodes" else WantedAction.MONITOR.label
    val items = listOfNotNull(
        ContextMenuItem.action(choice, icon = WantedAction.MONITOR.icon) { onMonitorShow(null) },
        if (isMonitored) {
            val stop = WantedAction.STOP_MONITORING
            ContextMenuItem.action(stop.label, icon = stop.icon, disabled = isBusy) { onStopMonitoring() }
        } else {
            null
        },
    )
    return ShowDownloads(
        lines = if (isShowPage) listOfNotNull(state) + decisions else emptyList(),
        menuItems = if (isShowPage && canChange) items else emptyList(),
        season = season,
        episodes = episodes,
    )
}

/** Older servers can't search. */
private suspend fun AnyStreamClient.hasSites(): Boolean =
    try {
        acquisitions.getSearchableProviders().isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

private suspend fun AnyStreamClient.canDownload(kind: MediaKind): Boolean =
    try {
        acquisitions.getLibraries().any { it.mediaKind == kind } && acquisitions.getQueue().clients.isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

internal fun MediaDetails.toDownloadTitle(): DownloadTitle {
    val isPart = response is SeasonResponse || response is EpisodeResponse
    return DownloadTitle(
        kind = if (response is MovieResponse) MediaKind.MOVIE else MediaKind.TV,
        name = if (isPart) "${item.contentTitle} · $title" else title,
        metadataId = item.mediaId,
        // The links of a show aren't those of its episodes.
        hasFiles = libraryId != null || response.mediaLinks.any { it.canPlay() },
        libraryId = libraryId,
        rootId = rootId,
        isPart = isPart,
    )
}

/** What the server does for the title by itself, as far as it matters. */
internal fun TitleDownloads.shownWanted(
    acquisition: TitleAcquisition?,
    canPlay: Boolean,
): List<WantedLine> {
    val shown = wanted.filter { item ->
        val state = item.status.state
        when {
            state == null || state == WantedState.COMPLETE -> false
            state in SHOWN_BY_DOWNLOAD -> acquisition?.text(canPlay) == null
            canPlay -> state in SHOWN_WITH_FILE
            else -> true
        }
    }
    return shown.map { WantedLine(it.key.versionId.value, it.details.joinToString(" · "), it) } + show?.lines.orEmpty()
}

/** @param shown what the page has a button for. */
@Composable
internal fun WantedLines(
    lines: List<WantedLine>,
    shown: WantedAction?,
    onAction: (WantedItemModel, WantedAction) -> Unit,
) {
    lines.forEach { line ->
        key(line.key) {
            Div({ classes("as-media-wanted") }) {
                P({
                    classes("as-media-availability")
                    attr("role", "status")
                }) {
                    Text(line.text)
                }
                val item = line.item
                val actions = item?.actions.orEmpty().filter { it in LINE_ACTIONS && it != shown }
                if (line.button != null || actions.isNotEmpty()) {
                    Div({ classes("as-wanted-actions") }) {
                        line.button?.let { SettingsButton(it, isEnabled = line.isEnabled, onClick = line.onClick) }
                        if (item != null) actions.forEach { SettingsButton(it.label, isEnabled = !item.isBusy) { onAction(item, it) } }
                    }
                }
            }
        }
    }
}

/** What everybody can know about a title that isn't there. */
private val WantedStatus.publicText: String?
    get() = when (state) {
        WantedState.NOT_RELEASED, WantedState.NO_DATE -> availabilityText()
        WantedState.MISSING -> "Not found yet"
        else -> null
    }

/**
 * How far the download of the title is. Says that there is nothing to play when there is neither one nor a file.
 *
 * @param isExplained whether [WantedLines] say it better.
 */
@Composable
internal fun AvailabilityLine(
    acquisition: TitleAcquisition?,
    canPlay: Boolean,
    wanted: WantedStatus? = null,
    isExplained: Boolean = false,
) {
    val text = acquisition?.text(canPlay)
    if (acquisition == null || text == null) {
        if (!canPlay && !isExplained) {
            P({ classes("as-media-availability") }) { Text(wanted?.publicText ?: "Nothing to play in your library") }
        }
        return
    }
    Div({ classes("as-media-download") }) {
        P({
            classes("as-media-availability")
            attr("role", "status")
        }) {
            // Only those who manage downloads get its id, others can't open that page.
            if (acquisition.acquisitionId == null) Text(text) else CardLink("/downloads", { classes("as-download-link") }) { Text(text) }
        }
        val progress = acquisition.shownProgress
        if (progress != null) {
            Div({
                classes("as-download-progress")
                attr("aria-hidden", "true")
            }) { Div({ style { width((progress * 100).percent) } }) }
        }
    }
}
