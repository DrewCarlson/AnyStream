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
package anystream.ui.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.presentation.requests.NewSeason
import anystream.presentation.requests.NewTitleScreenModel
import anystream.ui.components.ActionMenu
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuGroup
import anystream.ui.components.SectionHeader
import anystream.ui.requests.RequestButton
import anystream.ui.requests.RequestDialogs
import anystream.ui.requests.TitleStatus
import anystream.ui.requests.WithdrawQuestion
import anystream.ui.requests.hasMainButton
import anystream.ui.requests.menuActions
import anystream.ui.theme.Space
import anystream.ui.util.hasWideDetails
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys

/** A movie or show that isn't in the library, and how to get it. */
@Composable
internal fun NewTitleScreen(
    model: NewTitleScreenModel,
    onRequestsClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayWhenReady: () -> Unit = {},
) {
    val hadSkeleton = remember { model !is NewTitleScreenModel.Loaded }
    when (model) {
        is NewTitleScreenModel.Loaded -> {
            key(model.details.mediaId) {
                NewTitleDetails(model, onRequestsClick, onBackClick, modifier.fadesIn(hadSkeleton), onPlayWhenReady)
            }
        }

        NewTitleScreenModel.Loading -> {
            MediaStatus(onBackClick, modifier) { MediaSkeleton() }
        }

        is NewTitleScreenModel.NotFound -> {
            MediaStatus(onBackClick, modifier) {
                EmptyState(model.message, Icons.Rounded.SearchOff, actionLabel = "Go back", onAction = onBackClick)
            }
        }

        is NewTitleScreenModel.LoadingFailed -> {
            MediaStatus(onBackClick, modifier) { ErrorState(model.message, model.onRetry) }
        }
    }
}

@Composable
private fun NewTitleDetails(
    model: NewTitleScreenModel.Loaded,
    onRequestsClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayWhenReady: () -> Unit = {},
) {
    val details = remember(model.details, model.genres) { model.details.copy(genres = model.genres.ifEmpty { model.details.genres }) }
    val messages = remember { SnackbarHostState() }
    val onTrailerClick = rememberTrailerOpener(messages)
    RequestDialogs(model.status, model.releases, messages)
    Box(modifier.fillMaxSize().consumeWindowInsets(WindowInsets.statusBars)) {
        val isWide = hasWideDetails
        val list = remember { FocusRequester() }
        val state = rememberLazyListState()
        val content = Modifier.contentWidth().padding(start = screenMargin, end = screenEndMargin)
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize().focusRequester(list).scrollsToEnds(state),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
        ) {
            item(key = "header") {
                TitleHeader(
                    details = details,
                    backdropUrl = model.pictures.wideUrl(isWide),
                    posterUrl = model.pictures.posterUrl,
                    isWide = isWide,
                    onMetadataClick = {},
                    scrollOffset = { if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset else 0 },
                ) { NewTitleActions(model, isWide, onTrailerClick, onRequestsClick, onPlayWhenReady) }
            }
            if (!isWide && details.hasSummary) item(key = "summary") { MediaSummary(details, content.padding(top = Space.m)) }
            if (model.seasons.isNotEmpty()) {
                item(key = "seasons") { SectionHeader("Seasons", Modifier.contentWidth().padding(top = Space.m)) }
                items(model.seasons, key = { it.number }, contentType = { "season" }) { SeasonRow(it, content) }
            }
        }
        TitleBar(
            title = details.name,
            isCollapsed = state.isScrolledPast(headerTop),
            content = list,
            onBackClick = onBackClick,
            topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
        )
        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
    }
}

@Composable
private fun NewTitleActions(
    model: NewTitleScreenModel.Loaded,
    isWide: Boolean,
    onTrailerClick: (url: String) -> Unit,
    onRequestsClick: () -> Unit,
    onPlayWhenReady: () -> Unit,
) {
    val status = model.status
    var isMenuOpen by rememberSaveable { mutableStateOf(false) }
    var isWithdrawing by rememberSaveable { mutableStateOf(false) }
    val menu = status.menuActions(model.onChooseRelease) { isWithdrawing = true }
    val hasMainButton = status.hasMainButton
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        TitleStatus(status, onRequestsClick)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            RequestButton(status, onPlayWhenReady, if (isWide) Modifier.width(220.dp) else Modifier.fillMaxWidth())
            Row {
                val trailerUrl = model.details.trailerUrl
                if (trailerUrl != null) {
                    QuietAction(
                        icon = Icons.Rounded.Movie,
                        text = "Trailer",
                        label = "Watch trailer",
                        onClick = { onTrailerClick(trailerUrl) },
                        modifier = Modifier.width(88.dp),
                        isFirst = !hasMainButton,
                    )
                }
                if (menu.isNotEmpty()) {
                    Box {
                        QuietAction(
                            icon = Icons.Rounded.MoreHoriz,
                            text = "More",
                            label = "More",
                            onClick = { isMenuOpen = true },
                            modifier = Modifier.width(88.dp),
                            isFirst = !hasMainButton && trailerUrl == null,
                        )
                        if (isMenuOpen) ActionMenu(listOf(MenuGroup(menu)), onDismiss = { isMenuOpen = false }, title = model.details.name)
                    }
                }
            }
        }
    }
    if (isWithdrawing) WithdrawQuestion(status, onDismiss = { isWithdrawing = false })
}

/** Nothing of it is here yet, so there is nothing to open. */
@Composable
private fun SeasonRow(
    season: NewSeason,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.scrollsWithKeys().semantics(mergeDescendants = true) {}.padding(vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(season.name, style = MaterialTheme.typography.titleMedium)
        season.details?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = SecondaryTextColor) }
    }
}
