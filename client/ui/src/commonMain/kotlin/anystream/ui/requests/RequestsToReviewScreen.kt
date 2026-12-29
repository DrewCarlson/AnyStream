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

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.presentation.requests.ApproveAllModel
import anystream.presentation.requests.RequestAction
import anystream.presentation.requests.RequestRow
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.requests.label
import anystream.routing.Routes
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.ScreenHeader
import anystream.ui.forms.ButtonKind
import anystream.ui.forms.FormButton
import anystream.ui.forms.QuestionDialog
import anystream.ui.music.rowMotion
import anystream.ui.profile.LoadingList
import anystream.ui.server.ServerPageBox
import anystream.ui.server.WarningColor
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.windowSize

/** What everybody has requested, for those who manage downloads. */
@Composable
internal fun RequestsToReviewScreen(
    model: RequestsToReviewModel,
    onOpen: (Routes) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val requests = model.requests
    val failure = model.failure
    // What was asked for, all requests or only those that are still waiting.
    var isApprovingAll by rememberSaveable { mutableStateOf(false) }
    var isApprovingWaiting by rememberSaveable { mutableStateOf(false) }
    ServerPageBox(model.feedback, modifier) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(title = "Requests", onBackClick = onBackClick, modifier = Modifier.listWidth()) {
                if (model.approveAll != null) {
                    val approveAll = MenuAction(ApproveAllModel.LABEL, Icons.Rounded.DoneAll) { isApprovingAll = true }
                    OverflowMenu(listOf(MenuGroup(approveAll)), isFilled = false)
                }
            }
            if (model.isForbidden) {
                EmptyState("You can't see these requests. Ask a server administrator for access.", Icons.Rounded.Lock)
                return@Column
            }
            Filters(model.filter, model.onFilter)
            model.waiting?.let { WaitingRequests(it, onApproveAllClick = { isApprovingWaiting = true }) }
            when {
                requests == null && failure != null -> ErrorState(failure, model.onRetry)

                requests == null -> LoadingList()

                requests.isEmpty() && failure == null -> EmptyState(model.emptyTitle, Icons.Rounded.CloudDownload)

                else -> key(model.filter) {
                    RequestList(requests.size, model.hasMore, model.isLoadingMore, failure, model.onLoadMore, model.onRetry) {
                        items(requests, key = { it.key }, contentType = { "request" }) { row ->
                            ReviewRow(row, onOpen, isFirst = row === requests.first(), modifier = Modifier.rowMotion())
                        }
                    }
                }
            }
        }
    }
    if (isApprovingAll) ApproveAllQuestion(model.approveAll) { isApprovingAll = false }
    if (isApprovingWaiting) ApproveAllQuestion(model.waiting) { isApprovingWaiting = false }
    model.review?.let { RequestReview(it) }
    model.releases?.let { ReleaseListScreen(it) }
    model.denial?.let { DenialForm(it) }
    model.question?.let { QuestionDialog(it) }
}

/** @param all null when somebody else was faster, then the question doesn't come back with the next request. */
@Composable
private fun ApproveAllQuestion(
    all: ApproveAllModel?,
    onClose: () -> Unit,
) {
    if (all == null) {
        val currentOnClose by rememberUpdatedState(onClose)
        LaunchedEffect(Unit) { currentOnClose() }
        return
    }
    QuestionDialog(
        title = all.question,
        text = all.note,
        confirm = ApproveAllModel.LABEL,
        onDismiss = onClose,
        onConfirm = {
            onClose()
            all.onApprove()
        },
        isDangerous = false,
    )
}

@Composable
private fun Filters(
    selected: RequestFilter,
    onFilter: (RequestFilter) -> Unit,
) {
    Row(
        modifier = Modifier.listWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.m, vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        RequestFilter.entries.forEach { filter ->
            key(filter) { ChoiceChip(filter.label, filter == selected, onClick = { onFilter(filter) }, modifier = Modifier.keepsFocus()) }
        }
    }
}

/** They were there before the server approved new ones by itself. */
@Composable
private fun WaitingRequests(
    waiting: ApproveAllModel,
    onApproveAllClick: () -> Unit,
) {
    Row(
        modifier = Modifier.listWidth().padding(horizontal = Space.m, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(waiting.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        FormButton(ApproveAllModel.LABEL, onApproveAllClick, Modifier.keepsFocus())
    }
}

@Composable
private fun ReviewRow(
    row: RequestRow,
    onOpen: (Routes) -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val title = row.request.title
    val isTelevision = LocalKeyFocus.current.isTelevision
    val possible = row.buttons.filter { !isTelevision || it.isForTelevision }
    // Beside the title there is only room for the long one, or for two short ones.
    val buttons = if (isTelevision && RequestAction.APPROVE !in possible) possible.take(1) else possible
    val menu = possible.drop(buttons.size) + row.menu.filter { !isTelevision || it.isForTelevision }
    val mainButton = remember { FocusRequester() }
    val titleFocus = remember { FocusRequester() }
    var wasPressed by remember { mutableStateOf(false) }
    // The buttons are gone after an approval. The focus stays here and doesn't go on to those of another request.
    LaunchedEffect(buttons.isEmpty()) {
        if (isTelevision && wasPressed && buttons.isEmpty()) titleFocus.requestFocus()
        wasPressed = false
    }
    val onAction = { action: RequestAction ->
        wasPressed = true
        // One press of a remote control approves nothing, the form comes first.
        row.onAction(if (isTelevision && action == RequestAction.APPROVE) RequestAction.OPTIONS else action)
    }
    Column(
        modifier
            .listWidth()
            .padding(vertical = Space.xxs)
            // Up and Down lead from one decision to the next, Left from there to the title.
            .then(
                if (!isTelevision || buttons.isEmpty()) Modifier else Modifier.focusProperties { onEnter = { mainButton.requestFocus() } },
            ).focusGroup(),
    ) {
        RequestTitleRow(
            request = row.request,
            scope = row.scope,
            isFirst = isFirst && (!isTelevision || buttons.isEmpty()),
            onClick = { onOpen(row.route) },
            focus = titleFocus,
            end = {
                if (isTelevision) {
                    Row(
                        Modifier.padding(end = Space.xs),
                        Arrangement.spacedBy(Space.xs),
                    ) { Buttons(row, buttons, onAction, isFirst, mainButton) }
                }
                OverflowMenu(
                    groups = listOf(
                        MenuGroup(menu.map { action -> MenuAction(action.label, action.icon) { if (!row.isBusy) row.onAction(action) } }),
                    ),
                    label = "More options for $title",
                    title = title,
                    isFilled = false,
                )
            },
        ) {
            SecondaryText(row.asked)
            row.status?.let { StatusLines(it.text, it.detail, it.progress, isLarge = false) }
            row.issue?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (row.isIssueExpected) colors.onSurfaceVariant else WarningColor,
                    // It is the answer to a button.
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (isTelevision && row.item.issue in NEEDS_RELEASE) SecondaryText(RequestsToReviewModel.CHOOSE_ELSEWHERE)
            row.earlier?.let { SecondaryText(it) }
        }
        if (buttons.isNotEmpty() && !isTelevision) {
            // Next to the poster three buttons don't fit on phones.
            val start = if (windowSize == WindowSize.COMPACT) Space.m else 84.dp
            FlowRow(
                modifier = Modifier.padding(start = start, end = Space.m, bottom = Space.xs),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) { Buttons(row, buttons, onAction) }
        }
        HorizontalDivider(Modifier.padding(horizontal = Space.m, vertical = Space.xxs), color = colors.outlineVariant)
    }
}

/** @param first the focus starts at its element, when [isFirst] is set also the one of the screen. */
@Composable
private fun Buttons(
    row: RequestRow,
    actions: List<RequestAction>,
    onAction: (RequestAction) -> Unit,
    isFirst: Boolean = false,
    first: FocusRequester? = null,
) = actions.forEachIndexed { index, action ->
    key(action) {
        FormButton(
            text = action.label,
            onClick = { onAction(action) },
            modifier = Modifier
                .keepsFocus(isFirst && index == 0)
                .then(if (first != null && index == 0) Modifier.focusRequester(first) else Modifier),
            kind = if (action == RequestAction.APPROVE) ButtonKind.MAIN else ButtonKind.NORMAL,
            isBusy = row.isBusy && index == 0,
            isEnabled = !row.isBusy || index == 0,
            label = "${action.label}: ${row.request.title}",
        )
    }
}

/** What only goes on with a release that somebody has chosen. */
private val NEEDS_RELEASE = setOf(RequestIssue.NOTHING_SUITABLE, RequestIssue.MANAGED_ELSEWHERE, RequestIssue.NEEDS_CHOICE)

/** The list of releases needs a touch screen or a mouse. */
private val RequestAction.isForTelevision: Boolean get() = this != RequestAction.CHOOSE_RELEASE && this != RequestAction.OPTIONS

private val RequestAction.icon: ImageVector
    get() = when (this) {
        RequestAction.APPROVE -> Icons.Rounded.CloudDownload
        RequestAction.CHOOSE_RELEASE -> Icons.Rounded.Search
        RequestAction.DENY -> Icons.Rounded.Block
        RequestAction.OPTIONS -> Icons.Rounded.Tune
        RequestAction.TRY_AGAIN -> Icons.Rounded.Refresh
        RequestAction.FIND_REST -> Icons.Rounded.CloudDownload
        RequestAction.SHOW_DOWNLOAD -> Icons.Rounded.Downloading
        RequestAction.STOP_LOOKING -> Icons.Rounded.SearchOff
    }
