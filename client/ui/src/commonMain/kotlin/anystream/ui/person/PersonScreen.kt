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
package anystream.ui.person

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.presentation.person.PersonScreenModel
import anystream.presentation.person.PersonTitleModel
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.PersonImage
import anystream.ui.components.PosterCard
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.components.SkeletonGrid
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.TitleBar
import anystream.ui.media.contentWidth
import anystream.ui.media.fadesIn
import anystream.ui.media.isScrolledPast
import anystream.ui.media.titleBarHeight
import anystream.ui.music.HeaderLayout
import anystream.ui.music.asCardWidth
import anystream.ui.music.roundCoverHeight
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize

@Composable
fun PersonScreen(
    model: PersonScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = model as? PersonScreenModel.Loaded
    val hadSkeleton = remember { loaded == null }
    val gridState = rememberLazyGridState()
    val grid = remember { FocusRequester() }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        when (model) {
            is PersonScreenModel.Loaded -> {
                PersonTitles(model, gridState, onMediaClick, Modifier.fadesIn(hadSkeleton).focusRequester(grid))
            }

            is PersonScreenModel.LoadingFailed -> {
                ErrorState("Couldn't load this person.", model.onRetry)
            }

            PersonScreenModel.Loading -> {
                PersonSkeleton()
            }

            PersonScreenModel.NotFound -> {
                EmptyState(
                    message = "There's no information about this person on your server.",
                    icon = Icons.Rounded.PersonOff,
                    actionLabel = "Go back",
                    onAction = onBackClick,
                )
            }
        }
        TitleBar(
            title = loaded?.person?.name.orEmpty(),
            isCollapsed = gridState.isScrolledPast(roundCoverHeight),
            content = grid.takeIf { loaded != null },
            onBackClick = onBackClick,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun PersonTitles(
    model: PersonScreenModel.Loaded,
    state: LazyGridState,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = windowSize.cardSpacing
    LazyVerticalGrid(
        columns = GridCells.Adaptive(windowSize.minGridPosterWidth.asCardWidth()),
        state = state,
        modifier = modifier.contentWidth().scrollsToEnds(state),
        verticalArrangement = Arrangement.spacedBy(spacing + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        contentPadding = PaddingValues(
            start = screenMargin,
            // The first title gets larger with the focus.
            top = titleBarHeight + Space.xs,
            end = screenEndMargin,
            bottom = Space.l + navigationBarHeight(),
        ),
    ) {
        item(key = "person", span = { GridItemSpan(maxLineSpan) }) { PersonHeader(model) }
        titles("Movies", model.movies, model.userStates, isFirst = true, onMediaClick)
        titles("Shows", model.tvShows, model.userStates, isFirst = model.movies.isEmpty(), onMediaClick)
    }
}

@Composable
private fun PersonHeader(model: PersonScreenModel.Loaded) {
    val imageSize = roundCoverHeight
    HeaderLayout(coverRatio = 1f, height = imageSize, cover = { PersonImage(model.person, imageSize) }, hasMargins = false) { textAlign ->
        Text(
            text = model.person.name,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = textAlign,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = when (val count = model.movies.size + model.tvShows.size) {
                0 -> "No titles in your library"
                1 -> "1 title in your library"
                else -> "$count titles in your library"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = SecondaryTextColor,
            textAlign = textAlign,
        )
    }
}

/** The shape of a person while they are loading. */
@Composable
private fun PersonSkeleton() {
    Skeleton(Modifier.contentWidth().fillMaxSize()) {
        Column(Modifier.padding(top = titleBarHeight + Space.xs), verticalArrangement = Arrangement.spacedBy(Space.l)) {
            HeaderLayout(coverRatio = 1f, height = roundCoverHeight, cover = { SkeletonBox(it, Corners.full) }) {
                SkeletonBox(Modifier.width(180.dp).height(28.dp))
                SkeletonBox(Modifier.padding(top = Space.xs).width(120.dp).height(14.dp))
            }
            SkeletonGrid(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = screenMargin, end = screenEndMargin),
                minCardWidth = windowSize.minGridPosterWidth.asCardWidth(),
            )
        }
    }
}

private fun LazyGridScope.titles(
    name: String,
    titles: List<PersonTitleModel>,
    userStates: Map<MetadataId, UserMediaState>,
    isFirst: Boolean,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    if (titles.isEmpty()) return
    item(key = name, span = { GridItemSpan(maxLineSpan) }) {
        Text(
            text = name,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = Space.xs).semantics { heading() },
        )
    }
    itemsIndexed(titles, key = { _, (title) -> title.id.value }, contentType = { _, _ -> "title" }) { index, (title, role) ->
        PosterCard(
            title = title.name,
            mediaId = title.id,
            onClick = { onMediaClick(title.id) },
            onPlayClick = null,
            width = Dp.Unspecified,
            subtitle = listOfNotNull(title.year, role.ifEmpty { null }).joinToString(" · ").ifEmpty { null },
            state = userStates[title.id],
            isFirst = isFirst && index == 0,
        )
    }
}
