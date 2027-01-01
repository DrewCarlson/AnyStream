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
package anystream.ui.requests

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import anystream.presentation.policies.ReleaseScoreModel
import anystream.presentation.releases.KEPT_FILE_CHOICES
import anystream.presentation.releases.ReleaseAction
import anystream.presentation.releases.ReleaseLink
import anystream.presentation.releases.ReleaseListModel
import anystream.presentation.releases.ReleaseModel
import anystream.presentation.releases.ReleaseOrder
import anystream.presentation.releases.ReleaseSorting
import anystream.presentation.releases.SearchStatus
import anystream.presentation.releases.releaseNameWords
import anystream.presentation.requests.RequestReleasesModel
import anystream.presentation.requests.RequestedSeasonModel
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.PageActionButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.forms.ButtonKind
import anystream.ui.forms.ButtonRow
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.FormButton
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormProblem
import anystream.ui.forms.FramePlace
import anystream.ui.forms.FrameSurface
import anystream.ui.forms.OptionColor
import anystream.ui.forms.OptionCorners
import anystream.ui.forms.OptionRow
import anystream.ui.forms.PressSurface
import anystream.ui.forms.RowContent
import anystream.ui.forms.SuccessColor
import anystream.ui.platform.formDialogProperties
import anystream.ui.policies.ReleaseLabels
import anystream.ui.policies.ScoreParts
import anystream.ui.policies.readsWithKeys
import anystream.ui.server.WarningColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.hasWideDetails
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsVertically
import anystream.ui.util.windowSize
import anystream.util.ignoreFailure
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The releases for a request on top of the page that has asked for them. The details of one are above it. */
@Composable
internal fun ReleaseListScreen(model: RequestReleasesModel) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val releases = model.releases
    Dialog(onDismissRequest = model.onClose, properties = formDialogProperties()) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            FrameSurface(FramePlace.SCREEN, model.heading, canPull = false, onOutside = {}) {
                ScreenHeader(model.heading, onBackClick = model.onClose) {
                    releases?.sorting?.let { SortReleasesButton(it) }
                    if (releases != null && !releases.status.isSearching) SearchAgainButton(releases.onSearchAgain)
                }
                val failure = model.failure
                val isWide = hasWideDetails
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (isWide && model.seasons.isNotEmpty()) SeasonColumn(model)
                    Column(Modifier.weight(1f)) {
                        if (!isWide && model.seasons.isNotEmpty()) SeasonChips(model)
                        when {
                            failure != null -> {
                                ErrorState(
                                    failure,
                                    model.onRetry,
                                    other = model.onSetUpFileNames?.let { MenuAction("Set up file names", onClick = it) },
                                )
                            }

                            releases == null -> {
                                StatusScreen()
                            }

                            else -> {
                                key(model.seasons.find { it.isSelected }?.number) { ReleaseList(releases) { openId = it.id } }
                            }
                        }
                    }
                }
                if (openId == null) (model.error ?: releases?.error)?.let { FormProblem(it, Modifier.listWidth().padding(Space.m)) }
                Buttons(model)
            }
        }
    }
    val release = openId?.let { releases?.find(it) }
    if (releases != null && release != null) {
        ReleaseDetails(
            release = release,
            error = model.error ?: releases.error,
            onDownload = { order, replacesKept -> releases.onDownload(release, order, replacesKept) },
            onClose = { openId = null },
        )
    }
    releases?.fileChoice?.let { ReleaseFileDialog(it) }
}

/** On phones the title needs the room of its text. */
@Composable
private fun SearchAgainButton(onClick: () -> Unit) {
    if (windowSize == WindowSize.COMPACT) {
        IconButton(onClick, Modifier.keepsFocus()) { Icon(Icons.Rounded.Refresh, contentDescription = SEARCH_AGAIN) }
    } else {
        PageActionButton(Icons.Rounded.Refresh, SEARCH_AGAIN, onClick)
    }
}

@Composable
private fun SortReleasesButton(sorting: ReleaseSorting) {
    val order = sorting.order
    val sorts = sorting.options.map { (sort, label) ->
        MenuAction(label, isSelected = sort == order.sort) { if (sort != order.sort) sorting.onChange(ReleaseOrder(sort)) }
    }
    val directions = listOf(ReleaseOrder(order.sort), ReleaseOrder(order.sort).reversed).mapNotNull { choice ->
        choice.directionLabel?.let { label -> MenuAction(label, isSelected = choice == order) { sorting.onChange(choice) } }
    }
    OverflowMenu(
        groups = listOfNotNull(MenuGroup(sorts, "Sort by"), MenuGroup(directions, "Order").takeIf { directions.isNotEmpty() }),
        label = "Sort",
        isFilled = false,
        icon = Icons.AutoMirrored.Rounded.Sort,
        state = listOfNotNull(sorting.options.find { it.first == order.sort }?.second, order.directionLabel).joinToString(),
    )
}

private const val SEARCH_AGAIN = "Search again"

@Composable
private fun ColumnScope.Buttons(model: RequestReleasesModel) {
    val onFindRest = model.onFindRest
    if (onFindRest == null && !model.hasAdded) return
    HorizontalDivider(color = colors.outlineVariant)
    ButtonRow(Modifier.align(Alignment.End).widthOfButtons().padding(horizontal = Space.m, vertical = Space.s)) {
        if (onFindRest != null) FormButton("Find the rest automatically", onFindRest, isBusy = model.isBusy)
        FormButton("Done", model.onClose, kind = ButtonKind.MAIN)
    }
}

@Composable
private fun Modifier.widthOfButtons(): Modifier = if (hasWideDetails) width(520.dp) else fillMaxWidth()

/** Beside the releases, so that the next season is one press away. */
@Composable
private fun SeasonColumn(model: RequestReleasesModel) {
    Column(
        modifier = Modifier
            .width(280.dp)
            .scrollsVertically()
            .selectableGroup()
            .padding(start = Space.m, top = Space.xs, bottom = Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        model.seasons.forEach { season ->
            key(season.number) {
                OptionRow(season.label, season.isSelected, onChoose = { model.onSelectSeason(season.number) }, detail = season.text)
            }
        }
    }
}

@Composable
private fun SeasonChips(model: RequestReleasesModel) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.m, vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        model.seasons.forEach { season ->
            key(season.number) {
                ChoiceChip(season.chipLabel, season.isSelected, onClick = { model.onSelectSeason(season.number) }, Modifier.keepsFocus())
            }
        }
    }
}

private val RequestedSeasonModel.chipLabel: String get() = "$label · $text"

@Composable
private fun ReleaseList(
    model: ReleaseListModel,
    onOpen: (ReleaseModel) -> Unit,
) {
    val state = rememberLazyListState()
    val use = remember { ListUse() }
    val order = model.sorting?.order
    val suitable = rememberCalmly(model.suitable, use, order)
    val unsuitable = rememberCalmly(model.unsuitable, use, order)
    var showsUnsuitable by rememberSaveable { mutableStateOf(false) }
    // Nothing else is there to choose from.
    val hasOnlyUnsuitable = suitable.isEmpty() && unsuitable.isNotEmpty() && !model.status.isSearching
    LazyColumn(
        state = state,
        modifier = Modifier
            .fillMaxSize()
            .notesUse(use)
            .fadesAtEnds(state)
            .scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l),
    ) {
        item(key = "status") { SearchProgress(model.status, Modifier.listWidth()) }
        model.empty?.let { empty ->
            item(key = "empty") {
                EmptyState(
                    message = listOfNotNull(empty.title, empty.text).joinToString("\n"),
                    icon = if (empty.isFailure) Icons.Rounded.ErrorOutline else Icons.Rounded.SearchOff,
                )
            }
        }
        model.noneBetterText?.let { text ->
            item(key = "none-better") {
                Text(
                    text,
                    Modifier.listWidth().padding(horizontal = Space.m, vertical = Space.xs),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        model.policyText?.let { item(key = "policy") { SecondaryText(it, Modifier.listWidth().padding(horizontal = Space.m)) } }
        items(model.notices) { SecondaryText(it, Modifier.listWidth().padding(horizontal = Space.m, vertical = Space.xs)) }
        // The details name the files that it replaces.
        releaseItems(suitable, bestId = model.best?.id, hasButton = model.first != null, onOpen) {
            if (it.action == ReleaseAction.REPLACE) onOpen(it) else model.onDownload(it, null, false)
        }
        if (hasOnlyUnsuitable) {
            item(key = "none") {
                Text("No suitable releases", Modifier.listWidth().padding(Space.m), style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (unsuitable.isNotEmpty()) {
            val isOpen = showsUnsuitable || hasOnlyUnsuitable
            item(key = "unsuitable") {
                UnsuitableHeading(unsuitable.size, isOpen, onToggle = { showsUnsuitable = !isOpen }.takeUnless { hasOnlyUnsuitable })
            }
            if (isOpen) releaseItems(unsuitable, bestId = null, hasButton = false, onOpen) {}
        }
    }
}

/**
 * Only the first one has a button. The names of the others are read before one is downloaded. While the order is held, the best one can
 * be further down, but the button stays where it is.
 */
private fun LazyListScope.releaseItems(
    releases: List<ReleaseModel>,
    bestId: String?,
    hasButton: Boolean,
    onOpen: (ReleaseModel) -> Unit,
    onDownload: (ReleaseModel) -> Unit,
) = items(releases, key = { it.id }, contentType = { "release" }) { release ->
    val isFirst = release === releases.first()
    val canDownload = release.action == ReleaseAction.DOWNLOAD || release.action == ReleaseAction.REPLACE
    ReleaseRow(
        release = release,
        isBest = release.id == bestId,
        onOpen = { onOpen(release) },
        onDownload = { onDownload(release) }.takeIf { hasButton && isFirst && canDownload },
    )
    release.explanation?.let { WhyThisOne(it, release.score) }
}

@Composable
private fun SearchProgress(
    status: SearchStatus,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(horizontal = Space.m, vertical = Space.xs), Arrangement.spacedBy(Space.xxs)) {
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (status.isSearching) {
                CircularProgressIndicator(Modifier.size(16.dp).clearAndSetSemantics {}, color = colors.onSurfaceVariant, strokeWidth = 2.dp)
            }
            val text = status.text ?: "Searching…".takeIf { status.isSearching }
            if (text != null) SecondaryText(text)
        }
        status.failures.forEach { SecondaryText(it) }
    }
}

@Composable
private fun UnsuitableHeading(
    count: Int,
    isOpen: Boolean,
    onToggle: (() -> Unit)?,
) {
    val toggle = if (onToggle == null) {
        Modifier.semantics { heading() }
    } else {
        Modifier
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = if (isOpen) "Shown" else "Hidden" }
    }
    Row(
        modifier = Modifier
            .listWidth()
            .padding(horizontal = Space.xs)
            .then(toggle)
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Not suitable ($count)", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (onToggle != null) {
            val icon = if (isOpen) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight
            Icon(icon, contentDescription = null, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReleaseRow(
    release: ReleaseModel,
    isBest: Boolean,
    onOpen: () -> Unit,
    onDownload: (() -> Unit)?,
) {
    Row(Modifier.listWidth().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .keepsFocus()
                .focusShape(Corners.small)
                .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onOpen)
                .heightIn(min = 56.dp)
                .padding(Space.xs),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            val score = release.score
            if (score == null) {
                Text(release.quality, style = MaterialTheme.typography.titleMedium)
                SecondaryText((listOfNotNull(release.part) + release.details).joinToString(" · "))
            } else {
                ScoredHeading(release, score, isBest)
                release.part?.let { SecondaryText(it) }
                ReleaseLabels(release.labels, Modifier.padding(vertical = 2.dp))
                release.sites?.let { SecondaryText(it) }
            }
            release.reasons.firstOrNull()?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = WarningColor)
            }
            (release.hints + listOfNotNull(release.warning)).forEach { SecondaryText(it) }
            if (isBest) release.note?.let { SecondaryText(it) }
            ReleaseName(release.name)
        }
        when {
            release.isAdded -> Row(
                modifier = Modifier.padding(horizontal = Space.xs).semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(Space.xxs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null, Modifier.size(18.dp))
                Text("Added", style = MaterialTheme.typography.bodyMedium)
            }

            onDownload != null -> FormButton(
                text = if (release.isAdding) "Adding…" else "Download",
                onClick = onDownload,
                modifier = Modifier.padding(horizontal = Space.xs).keepsFocus(),
                kind = if (release.isAdvised) ButtonKind.MAIN else ButtonKind.NORMAL,
                isBusy = release.isAdding,
                label = "Download ${release.name}",
            )

            release.isAdding -> SecondaryText("Adding…", Modifier.padding(horizontal = Space.xs))
        }
    }
}

@Composable
private fun ScoredHeading(
    release: ReleaseModel,
    score: ReleaseScoreModel,
    isBest: Boolean,
) = Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
    Text(release.heading, style = MaterialTheme.typography.titleMedium)
    // The first reason tells why it is refused.
    if (score.refused == null) {
        Text(
            text = if (isBest) "${score.percentText} · Best match" else score.percentText,
            style = MaterialTheme.typography.titleMedium,
            color = if (isBest) SuccessColor else colors.onSurface,
        )
    }
}

/** Below the best release. Its items are in the details where there is no room for them. */
@Composable
private fun WhyThisOne(
    text: String,
    score: ReleaseScoreModel?,
) = Column(
    modifier = Modifier
        .listWidth()
        .padding(horizontal = Space.m, vertical = Space.xs)
        .clip(Corners.medium)
        .background(colors.surfaceContainerHigh)
        .padding(Space.m),
) {
    Text("Why this one", style = MaterialTheme.typography.titleSmall)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    if (score != null && hasWideDetails && !LocalKeyFocus.current.isTelevision) {
        ScoreParts(score.parts, Modifier.padding(top = Space.s))
    }
}

/** The complete name. Its lines only end after a dot or a space. */
@Composable
internal fun ReleaseName(
    name: String,
    modifier: Modifier = Modifier,
) = Text(
    text = remember(name) { breakableReleaseName(name) },
    style = MaterialTheme.typography.bodySmall,
    color = colors.onSurfaceVariant,
    modifier = modifier,
)

/** A space without a width. */
private const val LINE_END = "\u200B"

internal fun breakableReleaseName(name: String): String = releaseNameWords(name).joinToString(LINE_END)

@Composable
private fun FileNames(names: List<String>) = names.forEach { SecondaryText(it) }

@Composable
private fun ReleaseDetails(
    release: ReleaseModel,
    error: String?,
    onDownload: (episodeOrder: String?, replacesKept: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val choices = release.episodeChoices
    var order by rememberSaveable(release.id) { mutableStateOf<String?>(null) }
    var replacesKept by rememberSaveable(release.id) { mutableStateOf(false) }
    val wasAdded = remember(release.id) { release.isAdded }
    val currentOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(release.isAdded) { if (release.isAdded && !wasAdded) currentOnClose() }
    val action = release.action.takeUnless { release.isAdded }
    val label = (if (replacesKept && action == ReleaseAction.DOWNLOAD) ReleaseAction.REPLACE else action)?.label
    FormFrame(
        title = if (release.score == null) release.quality else release.heading,
        mainText = label,
        onMain = { onDownload(order, replacesKept) },
        onClose = onClose,
        hasChanges = false,
        isBusy = release.isAdding,
        isLow = true,
        canSend = choices.isEmpty() || order != null,
    ) {
        // Nothing can be selected with a remote control, which would only stop here.
        if (isTelevision) SecondaryText(release.name) else SelectionContainer { SecondaryText(release.name) }
        if (release.reasons.isNotEmpty()) {
            FieldLabel("Not suitable", Modifier.padding(top = Space.m))
            release.reasons.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = WarningColor) }
        }
        if (choices.isNotEmpty() && label != null) {
            FieldLabel("How are the episodes counted?", Modifier.padding(top = Space.m))
            Column(Modifier.selectableGroup(), Arrangement.spacedBy(Space.xs)) {
                choices.forEach { choice ->
                    key(choice.order) { OptionRow(choice.label, isChosen = order == choice.order, onChoose = { order = choice.order }) }
                }
            }
        }
        if (release.keptFiles.isNotEmpty() && label != null) {
            FieldLabel("Files in your library", Modifier.padding(top = Space.m))
            Column(Modifier.selectableGroup(), Arrangement.spacedBy(Space.xs)) {
                KEPT_FILE_CHOICES.forEach { (text, replaces) ->
                    key(replaces) { OptionRow(text, isChosen = replacesKept == replaces, onChoose = { replacesKept = replaces }) }
                }
                FileNames(release.keptFiles)
            }
        }
        release.score?.let { score ->
            Column(Modifier.padding(top = Space.m).readsWithKeys()) {
                FieldLabel(if (score.refused == null) "${score.percentText} match" else score.text)
                release.explanation?.let { Text(it, Modifier.padding(bottom = Space.s), style = MaterialTheme.typography.bodyMedium) }
                ScoreParts(score.parts)
            }
        }
        Column(Modifier.padding(top = Space.m), Arrangement.spacedBy(Space.xs)) {
            (release.hints + listOfNotNull(release.warning)).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (label != null) release.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            FileNames(release.replacedFiles)
            release.facts.forEach { (name, value) ->
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(Space.m),
                ) {
                    SecondaryText(name, Modifier.width(120.dp))
                    Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        release.links.forEach { ReleaseSiteLink(it, Modifier.padding(top = Space.xs)) }
        error?.let { FormProblem(it, Modifier.padding(top = Space.m)) }
    }
}

/** To the page of the site about a release. */
@Composable
internal fun ReleaseSiteLink(
    link: ReleaseLink,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    PressSurface(
        modifier = modifier.keepsFocus(),
        pressModifier = Modifier.clickable(role = Role.Button) { ignoreFailure { uriHandler.openUri(link.url) } },
        shape = OptionCorners,
        color = OptionColor,
    ) {
        RowContent("Open on ${link.siteName}") {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = colors.onSurfaceVariant)
        }
    }
}

/** How long a list stays as it is after somebody has touched it. */
private val CALM_AFTER = 1.seconds
private val CALM_CHECK = 100.milliseconds

private class ListUse {
    private var last: TimeMark? = null
    val isRecent: Boolean get() = last?.let { it.elapsedNow() < CALM_AFTER } == true

    fun note() {
        last = TimeSource.Monotonic.markNow()
    }
}

private fun Modifier.notesUse(use: ListUse): Modifier =
    onPreviewKeyEvent {
        use.note()
        false
    }.pointerInput(use) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial)
                use.note()
            }
        }
    }

/** New releases are last until nobody is about to press something, so that no other one gets under the finger. */
@Composable
private fun rememberCalmly(
    releases: List<ReleaseModel>,
    use: ListUse,
    arrangement: ReleaseOrder?,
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
