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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.AcquisitionsException
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.EmptyState
import anystream.components.ErrorState
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.Disclosure
import anystream.components.settings.FooterButton
import anystream.components.settings.focusInPlace
import anystream.components.settings.hasLostFocus
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.presentation.releases.DownloadTargetState
import anystream.presentation.releases.DownloadTitle
import anystream.presentation.releases.EmptyReleases
import anystream.presentation.releases.ReleaseAction
import anystream.presentation.releases.ReleaseListModel
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.releases.ReleaseListProps
import anystream.presentation.releases.ReleaseModel
import anystream.presentation.requests.RequestAction
import anystream.presentation.requests.RequestReleasesModel
import anystream.screens.settings.sections.LoadingText
import kotlinx.browser.document
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Longer lists are only shown on request. */
internal const val RELEASES_SHOWN = 50

/** For those who can't add one. */
internal const val ASK_FOR_SITE = "Ask a server administrator to add a site."

/** The part of a title that is looked at first. */
internal class ReleasesStart(
    val seasonId: MetadataId? = null,
    val episodeId: MetadataId? = null,
)

/** Searches the sites for a title, and downloads what is chosen. */
@Composable
internal fun ReleasesDialog(
    title: DownloadTitle,
    start: ReleasesStart = ReleasesStart(),
    canConfigure: Boolean,
    onAdded: (AcquisitionInfo) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val state = remember {
        DownloadTargetState(title).apply {
            seasonId = start.seasonId
            episodeId = start.episodeId
        }
    }
    var target by remember { mutableStateOf<AcquisitionTarget?>(null) }
    LaunchedEffect(state.seasonId, state.episodeId, state.libraryId, state.versionId, state.needsLibrary) {
        state.loadLibraries(client)
        state.loadWanted(client)
        target = state.toTarget(client)
    }
    val toaster = LocalToaster.current
    val model = remember(client) { ReleaseListPresenter(client) }
        .model(ReleaseListProps(target, onAdded, onLateProblem = { toaster.show(it, ToastLevel.Error) }))
    LaunchedEffect(model.needsLibrary) {
        if (model.needsLibrary) state.onFailure(AcquisitionsException(AcquisitionProblem.LIBRARY_REQUIRED))
    }
    var openId by remember { mutableStateOf<String?>(null) }
    ReleasesFrame(
        heading = "Releases for ${title.name}",
        model = model,
        onClose = onClose,
        choices = { TargetFields(title, state) },
        footer = { FooterButton("Close", onClick = onClose) },
    ) { onOpen ->
        if (state.hasNoLibrary) {
            DialogError("There's no library for ${if (title.kind == MediaKind.MOVIE) "movies" else "shows"} yet.")
        } else {
            model.empty?.takeIf { !model.needsLibrary || state.choices.size < 2 }?.let { NoReleases(it, canConfigure) }
            Releases(model, onOpen)
        }
    }
}

/** The releases for what was requested, which stay open as long as something is missing. */
@Composable
internal fun RequestReleasesDialog(
    model: RequestReleasesModel,
    canConfigure: Boolean,
) {
    val list = model.releases
    ReleasesFrame(
        heading = model.heading,
        model = list,
        error = model.error,
        onClose = model.onClose,
        footer = {
            FooterButton(if (model.hasAdded) "Done" else "Close", onClick = model.onClose)
            model.onFindRest?.let { onFindRest ->
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Button)
                    if (model.isBusy) disabled()
                    onClick { onFindRest() }
                }) { Text(RequestAction.FIND_REST.label) }
            }
        },
    ) { onOpen ->
        val failure = model.failure
        when {
            failure != null -> {
                ErrorState(failure, body = null, model.onRetry)
                model.onSetUpFileNames?.let { onSetUp ->
                    Div({ classes("as-release-setup") }) {
                        Button({
                            classes("as-btn-secondary")
                            type(ButtonType.Button)
                            onClick { onSetUp() }
                        }) { Text("Set up file names") }
                    }
                }
            }

            list == null -> {
                LoadingText()
            }

            else -> {
                Div({ if (model.seasons.isNotEmpty()) classes("as-request-releases") }) {
                    if (model.seasons.isNotEmpty()) RequestedSeasons(model)
                    Div {
                        list.empty?.let { NoReleases(it, canConfigure) }
                        Releases(list, onOpen)
                    }
                }
            }
        }
    }
}

@Composable
private fun RequestedSeasons(model: RequestReleasesModel) {
    Div({
        classes("as-request-seasons")
        attr("role", "group")
        attr("aria-label", "Seasons")
    }) {
        model.seasons.forEach { season ->
            key(season.number) {
                Button({
                    type(ButtonType.Button)
                    attr("aria-pressed", season.isSelected.toString())
                    onClick { model.onSelectSeason(season.number) }
                }) {
                    Span { Text(season.label) }
                    Span({ classes("as-setting-hint") }) { Text(season.text) }
                }
            }
        }
    }
}

/**
 * @param model null as long as it isn't known what to search for
 * @param content gets what shows the details of a release
 */
@Composable
private fun ReleasesFrame(
    heading: String,
    model: ReleaseListModel?,
    error: String? = null,
    onClose: () -> Unit,
    choices: @Composable () -> Unit = {},
    footer: @Composable () -> Unit,
    content: @Composable (onOpen: (ReleaseModel) -> Unit) -> Unit,
) {
    var openId by remember { mutableStateOf<String?>(null) }
    DialogFrame(heading, onClose, attrs = { classes("as-form-dialog", "as-releases-dialog") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2({
                    tabIndex(-1)
                    attr("autofocus", "")
                }) { Text(heading) }
                model?.policyText?.let { P({ classes("as-setting-hint") }) { Text(it) } }
                choices()
                model?.let { ReleaseSearchStatus(it.status, it.sorting, it.onSearchAgain) }
            }
            Div({ classes("as-form-body") }) { content { openId = it.id } }
            (error ?: model?.error?.takeIf { openId == null })?.let { ReleaseError(it) }
            Div({ classes("as-form-footer") }) { footer() }
        }
        openId?.let { model?.find(it) }?.let { release ->
            ReleaseDetailsDialog(
                release = release,
                error = model?.error,
                onDownload = { order, replacesKept -> model?.onDownload(release, order, replacesKept) },
                onClose = { openId = null },
            )
        }
        model?.fileChoice?.let { ReleaseFileDialog(it) }
    }
}

/** Nothing when there is nothing to choose. */
@Composable
private fun TargetFields(
    title: DownloadTitle,
    state: DownloadTargetState,
) {
    val showId = title.metadataId.takeIf { title.kind == MediaKind.TV && !title.isPart }
    Div({ classes("as-release-target") }) {
        if (showId != null) EpisodeFields(showId, state, "Whole show", "Whole season")
        if (state.choosesLibrary) {
            DialogSelect("Library", state.choices.map { it.id to it.name }, state.library?.id) { state.libraryId = it }
        }
        if (state.choosesVersion) {
            DialogSelect("Version", state.versionOptions, state.versionId ?: state.versions.first().id) { state.versionId = it }
        }
    }
}

@Composable
private fun Releases(
    model: ReleaseListModel,
    onOpen: (ReleaseModel) -> Unit,
) {
    model.noneBetterText?.let { P({ classes("as-release-none-better") }) { Text(it) } }
    model.notices.forEach { P({ classes("as-setting-hint", "as-release-notice") }) { Text(it) } }
    val suitable = model.suitable
    val order = model.sorting?.order
    if (suitable.isNotEmpty()) {
        ReleaseItems(suitable, order, primaryId = model.best?.id) { release ->
            ReleaseRow(
                release = release,
                isPrimary = release.id == model.best?.id,
                onOpen = { onOpen(release) },
                onDownload = {
                    // The details name the files that it replaces.
                    if (release.action == ReleaseAction.REPLACE) onOpen(release) else model.onDownload(release, null, false)
                }.takeIf { release.action != null },
            )
        }
    }
    val unsuitable = model.unsuitable
    if (unsuitable.isEmpty()) return
    val rows = @Composable {
        ReleaseItems(unsuitable, order) { release ->
            // The details have all reasons, so they come first.
            val onDownload = { onOpen(release) }.takeIf { release.score != null && release.action != null }
            ReleaseRow(release, onOpen = { onOpen(release) }, onDownload = onDownload)
        }
    }
    val label = "Not suitable (${unsuitable.size})"
    when {
        // With a policy, it's a part of the answer what it refuses.
        suitable.isNotEmpty() && model.policyText != null -> {
            H3 { Text(label) }
            rows()
        }

        suitable.isNotEmpty() || model.status.isSearching -> {
            Disclosure(label) { rows() }
        }

        else -> {
            Div({ classes("as-release-none") }) { Text("No suitable releases") }
            H3 { Text(label) }
            rows()
        }
    }
}

/** How long a list stays as it is after somebody has moved in it. */
private val CALM_AFTER = 1.seconds
private val CALM_CHECK = 100.milliseconds

/** What somebody does with a list. */
private class ListUse {
    private var last: TimeMark? = null
    val isRecent: Boolean get() = last?.let { it.elapsedNow() < CALM_AFTER } == true

    fun note() {
        last = TimeSource.Monotonic.markNow()
    }
}

/** New releases are last until nobody is about to press something, so that no other one gets under the pointer. */
@Composable
private fun rememberCalmly(
    releases: List<ReleaseModel>,
    use: ListUse,
    arrangement: Any?,
): List<ReleaseModel> {
    val ids = releases.map { it.id }
    // Another order that somebody has chosen is there at once.
    var order by remember(arrangement) { mutableStateOf(ids) }
    LaunchedEffect(ids) {
        while (use.isRecent) delay(CALM_CHECK)
        order = ids
    }
    if (order == ids || !use.isRecent) return releases
    return releases.sortedBy { release -> order.indexOf(release.id).takeIf { it >= 0 } ?: order.size }
}

/**
 * @param arrangement how somebody has chosen to sort and filter them.
 * @param primaryId the one whose row looks different.
 */
@Composable
internal fun ReleaseItems(
    releases: List<ReleaseModel>,
    arrangement: Any?,
    primaryId: String? = null,
    row: @Composable (ReleaseModel) -> Unit,
) {
    var shown by remember { mutableStateOf(RELEASES_SHOWN) }
    val use = remember { ListUse() }
    val calm = rememberCalmly(releases, use, arrangement)
    Ul({
        classes("as-release-list")
        onMouseMove { use.note() }
        onTouchStart { use.note() }
        addEventListener("focusin") { use.note() }
    }) {
        calm.take(shown).forEach { release -> key(release.id) { row(release) } }
        val state = calm.map { Triple(it.id, it.isAdding, it.isAdded) } to primaryId
        // Before the page changes.
        val focused = remember(state) { document.activeElement }
        val focusedId = remember(state) { releaseIdAt(focused) }
        DisposableEffect(state) {
            // What moves or changes loses the focus.
            if (focusedId != null && hasLostFocus) {
                val isDownload = focused?.classList?.contains("as-release-main") == false
                val list = scopeElement
                (list.findReleaseDownload(focusedId).takeIf { isDownload } ?: list.findRelease(focusedId))?.focusInPlace()
            }
            onDispose { }
        }
    }
    if (releases.size > shown) {
        Button({
            classes("as-btn-secondary", "mt-2")
            type(ButtonType.Button)
            onClick { shown += RELEASES_SHOWN }
        }) { Text("Show more") }
    }
}

@Composable
internal fun NoReleases(
    empty: EmptyReleases,
    canConfigure: Boolean,
) {
    Div({ if (empty.isFailure) attr("role", "alert") }) {
        val text = if (empty.needsSites && !canConfigure) ASK_FOR_SITE else empty.text
        EmptyState(if (empty.isFailure) "bi-exclamation-circle" else "bi-search", empty.title, text)
        if (empty.needsSites && canConfigure) {
            Div({ classes("as-release-setup") }) { SiteSettingsLink() }
        }
    }
}
