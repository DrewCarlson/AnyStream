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
package anystream.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.description
import anystream.presentation.releases.NewTitle
import anystream.presentation.releases.NewTitlesModel
import anystream.presentation.search.SearchResult
import anystream.presentation.search.SearchResultType
import anystream.presentation.search.SearchScreenModel.State
import anystream.presentation.search.coverId
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MENU_LABEL
import anystream.ui.components.MediaImage
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.PersonImage
import anystream.ui.components.PosterCover
import anystream.ui.components.RoundIconButton
import anystream.ui.components.WatchedOverlay
import anystream.ui.components.opensMenu
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusInside
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Leaves room for a picture and two lines. */
internal val MIN_ROW_WIDTH = 340.dp

/** Of each kind, until only one of them is shown. */
private const val GROUP_LIMIT = 4

@Immutable
internal class ResultActions(
    val onOpen: (SearchResult) -> Unit,
    val onPlay: (MediaLinkId) -> Unit,
    val onMenu: (MediaCardModel) -> Unit,
    val onOpenNew: (NewTitle) -> Unit,
)

@Composable
internal fun SearchResults(
    state: State.Loaded,
    actions: ResultActions,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
    newTitles: NewTitlesModel? = null,
) {
    var chosenType by rememberSaveable { mutableStateOf<SearchResultType?>(null) }
    // The next results can be without it, or have nothing else. Then there are no chips to show everything again.
    val shownType = chosenType?.takeIf { type -> state.groups.size > 1 && state.groups.any { it.type == type } }
    val sections = remember(state, shownType) { state.sections(shownType) }
    val bestMatch = state.bestMatch.takeIf { shownType == null }
    // Without the key, new results above the visible ones stay out of sight.
    val gridState = key(bestMatch?.key, sections.map { section -> section.results.map(SearchResult::key) }) { rememberLazyGridState() }
    LaunchedEffect(gridState, scrollToTopRequests) {
        scrollToTopRequests.collect { launch { gridState.animateScrollToItem(0) } }
    }
    // On TVs the chips are above the results, another stop would be in the way between two groups.
    val hasLinks = !LocalKeyFocus.current.isTelevision

    Column(modifier.fillMaxSize()) {
        if (state.groups.size > 1) {
            TypeChips(state.groups.map { it.type }, shownType, onChoose = { chosenType = it })
        }
        ResultGrid(gridState) {
            if (bestMatch != null) {
                sectionTitle("Best match")
                item(key = bestMatch.key, span = { GridItemSpan(maxLineSpan) }, contentType = "best") { BestMatch(bestMatch, actions) }
            }
            sections.forEach { section ->
                val showAll = { chosenType = section.type }.takeIf { section.hasMore && hasLinks }
                if (shownType == null) sectionTitle(section.type.title, showAll)
                items(section.results, key = SearchResult::key, contentType = SearchResult::type) { ResultRow(it, actions) }
            }
            if (newTitles != null && shownType == null) newTitles(newTitles, actions)
        }
    }
}

/** When only these were found. */
@Composable
internal fun NewTitles(
    model: NewTitlesModel,
    actions: ResultActions,
    scrollToTopRequests: Flow<Unit>,
) {
    val gridState = rememberLazyGridState()
    LaunchedEffect(gridState, scrollToTopRequests) {
        scrollToTopRequests.collect { launch { gridState.animateScrollToItem(0) } }
    }
    ResultGrid(gridState) { newTitles(model, actions) }
}

@Composable
private fun ResultGrid(
    state: LazyGridState,
    content: LazyGridScope.() -> Unit,
) = LazyVerticalGrid(
    columns = GridCells.Adaptive(MIN_ROW_WIDTH),
    state = state,
    modifier = Modifier.fillMaxSize().scrollsToEnds(state),
    horizontalArrangement = Arrangement.spacedBy(Space.xs),
    // The rows have room around them for the color of the pressed one.
    contentPadding = PaddingValues(
        start = screenMargin - Space.xs,
        end = screenEndMargin - Space.xs,
        bottom = Space.l + navigationBarHeight(),
    ),
    content = content,
)

private fun LazyGridScope.newTitles(
    model: NewTitlesModel,
    actions: ResultActions,
) {
    if (model.isEmpty) return
    sectionTitle("Not in your library")
    val failure = model.failure
    val titles = model.titles.orEmpty()
    items(titles, key = { "new ${it.remoteId}" }, contentType = { "new" }) { NewTitleRow(it, onClick = { actions.onOpenNew(it) }) }
    if (failure != null) {
        item(key = "new failed", span = { GridItemSpan(maxLineSpan) }) { RetryMessage(failure, model.onRetry) }
    } else if (model.isSearching && titles.isEmpty()) {
        item(key = "new loading", span = { GridItemSpan(maxLineSpan) }) { SettingsMessage("Searching…") }
    }
}

@Composable
private fun NewTitleRow(
    title: NewTitle,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaImage(
            urls = remember(title.posterUrl) { listOfNotNull(title.posterUrl) },
            title = "",
            modifier = Modifier.height(84.dp).aspectRatio(POSTER_ASPECT_RATIO).clip(Corners.small),
        )
        val kind = if (title.kind == MediaKind.MOVIE) "Movie" else "Show"
        ResultText(title.title, listOfNotNull(kind, title.status ?: title.year?.toString()).joinToString(" · "), Modifier.weight(1f))
    }
}

private class Section(
    val type: SearchResultType,
    val results: List<SearchResult>,
    val hasMore: Boolean,
)

/** Everything of [shownType], or the start of every group without the best match, which is above them. */
private fun State.Loaded.sections(shownType: SearchResultType?): List<Section> {
    if (shownType != null) return groups.filter { it.type == shownType }.map { Section(it.type, it.results, hasMore = false) }
    val limit = if (groups.size == 1) Int.MAX_VALUE else GROUP_LIMIT
    return groups.mapNotNull { group ->
        val results = group.results.filter { it != bestMatch }
        Section(group.type, results.take(limit), hasMore = results.size > limit).takeIf { results.isNotEmpty() }
    }
}

@Composable
private fun TypeChips(
    types: List<SearchResultType>,
    selected: SearchResultType?,
    onChoose: (SearchResultType?) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = screenMargin, end = screenEndMargin),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        ChoiceChip("All", selected == null, onClick = { onChoose(null) }, modifier = Modifier.keepsFocus())
        types.forEach { type ->
            key(type) { ChoiceChip(type.title, selected == type, onClick = { onChoose(type) }, modifier = Modifier.keepsFocus()) }
        }
    }
}

private fun LazyGridScope.sectionTitle(
    title: String,
    onShowAll: (() -> Unit)? = null,
) = item(key = title, span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
    Row(
        modifier = Modifier.padding(start = Space.xs, top = Space.xs).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (onShowAll != null) {
            TextButton(
                onClick = onShowAll,
                modifier = Modifier.semantics { contentDescription = "Show all: $title" },
            ) { Text("Show all") }
        }
    }
}

/** What was probably searched for, larger and with a button to play it at once. */
@Composable
private fun BestMatch(
    result: SearchResult,
    actions: ResultActions,
) {
    val play = (result as? SearchResult.Title)?.card?.mediaLinkId?.let { { actions.onPlay(it) } }
    Row(
        modifier = Modifier
            .padding(horizontal = Space.xs)
            .widthIn(max = 720.dp)
            .fillMaxWidth()
            .keepsFocus()
            .focusInside()
            .resultClickable(result, actions, Corners.medium)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ResultPicture(result, size = 88.dp)
        ResultText(
            title = result.name,
            details = listOfNotNull(result.type.label, result.details).joinToString(" · "),
            modifier = Modifier.weight(1f),
        )
        if (play != null) RoundIconButton(Icons.Rounded.PlayArrow, "Play ${result.name}", play)
    }
}

@Composable
private fun ResultRow(
    result: SearchResult,
    actions: ResultActions,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .resultClickable(result, actions, Corners.small)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ResultPicture(result, size = 56.dp)
        ResultText(result.name, result.details, Modifier.weight(1f))
    }
}

/** Opens the result, or plays a track. The menu opens with a long or secondary click and its key. */
@Composable
private fun Modifier.resultClickable(
    result: SearchResult,
    actions: ResultActions,
    shape: Shape,
): Modifier {
    val card = (result as? SearchResult.Title)?.card
    val openMenu = card?.takeIf { it.actions.isNotEmpty() }?.let { { actions.onMenu(it) } }
    val play = when (result) {
        is SearchResult.Title -> result.card.mediaLinkId?.let { { actions.onPlay(it) } }
        is SearchResult.Track -> ({ actions.onOpen(result) })
        else -> null
    }
    return playsWithKey(play)
        .opensMenu(openMenu)
        .focusShape(shape)
        .combinedClickable(
            interactionSource = null,
            indication = ripple(focusRingShape = shape),
            onClickLabel = result.clickLabel,
            role = Role.Button,
            onLongClickLabel = MENU_LABEL.takeIf { openMenu != null },
            onLongClick = openMenu,
            onClick = { actions.onOpen(result) },
        ).semantics { card?.state?.description?.let { stateDescription = it } }
}

private val SearchResult.clickLabel: String
    get() = when (this) {
        is SearchResult.Title -> "Open details"
        is SearchResult.Collection -> "Open collection"
        is SearchResult.Artist -> "Open artist"
        is SearchResult.Album -> "Open album"
        is SearchResult.Track -> "Play"
        is SearchResult.AudiobookTitle -> "Open audiobook"
        is SearchResult.BookTitle -> "Open book"
        is SearchResult.PersonName -> "Show titles"
    }

@Composable
private fun ResultText(
    title: String,
    details: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!details.isNullOrEmpty()) {
            Text(
                text = details,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** @param size of a square picture. The others are as wide, or half as high again. */
@Composable
private fun ResultPicture(
    result: SearchResult,
    size: Dp,
) {
    when (result) {
        is SearchResult.Title -> TitlePicture(result.card, height = size * 1.5f)
        is SearchResult.Collection -> PosterCover(result.collection.posterIds, Modifier.width(size * 1.9f))
        is SearchResult.PersonName -> PersonImage(result.person, size)
        else -> ResultCover(result.coverId, size)
    }
}

@Composable
private fun ResultCover(
    coverId: MetadataId?,
    size: Dp,
) {
    val images = LocalImageProvider.current
    MediaImage(
        urls = remember(coverId) { listOfNotNull(coverId?.let { images.url("poster", it, 300) }) },
        title = "",
        modifier = Modifier.size(size).clip(Corners.small),
    )
}

@Composable
private fun TitlePicture(
    card: MediaCardModel,
    height: Dp,
) {
    val isEpisode = card.showId != null
    Box(
        modifier = Modifier
            .height(if (isEpisode) height * 0.7f else height)
            .aspectRatio(if (isEpisode) 16f / 9f else POSTER_ASPECT_RATIO)
            .clip(Corners.small),
    ) {
        val images = LocalImageProvider.current
        MediaImage(
            urls = remember(card.metadataId, card.showId) {
                listOfNotNull(
                    images.url("poster", card.metadataId, 300),
                    card.showId?.let { images.url("backdrop", it, 300) },
                )
            },
            title = "",
            modifier = Modifier.fillMaxSize(),
        )
        WatchedOverlay(card.state)
    }
}
