/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.ui.books

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.presentation.books.BookLibraryScreenModel
import anystream.presentation.books.BookSeriesScreenModel
import anystream.presentation.books.bookCountLabel
import anystream.presentation.books.bookLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.withoutFilters
import anystream.presentation.music.ALBUM_SORTS
import anystream.presentation.music.MusicState
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MessageBar
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.RefreshBox
import anystream.ui.components.ScreenHeader
import anystream.ui.components.UpdatingBar
import anystream.ui.components.icon
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.ChipRow
import anystream.ui.media.EmptyLibrary
import anystream.ui.media.FilterButton
import anystream.ui.media.FilterChips
import anystream.ui.media.LibraryFailure
import anystream.ui.media.NameOrderButton
import anystream.ui.media.NoMatches
import anystream.ui.media.SortButton
import anystream.ui.music.CoverGrid
import anystream.ui.music.LoadingCovers
import anystream.ui.music.PagedGrid

@Composable
internal fun BookLibraryScreen(
    model: BookLibraryScreenModel,
    onBookClick: (MetadataId) -> Unit,
    onSeriesClick: (LibraryId, name: String) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = model as? BookLibraryScreenModel.Loaded
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = loaded?.library?.name.orEmpty(), onBackClick = onBackClick, subtitle = loaded?.countLabel) {
            if (loaded != null) BookActions(loaded)
        }
        // Updates of the same kind of content must not reset the scroll position.
        AnimatedContent(targetState = model, contentKey = { it::class }) { targetState ->
            when (targetState) {
                is BookLibraryScreenModel.Loaded -> BookLibrary(targetState, onBookClick) { onSeriesClick(targetState.library.id, it) }
                BookLibraryScreenModel.Loading -> LoadingCovers(POSTER_ASPECT_RATIO)
                is BookLibraryScreenModel.LoadingFailed -> LibraryFailure(targetState.onRetry)
            }
        }
    }
}

@Composable
private fun BookLibrary(
    model: BookLibraryScreenModel.Loaded,
    onBookClick: (MetadataId) -> Unit,
    onSeriesClick: (name: String) -> Unit,
) {
    val shown = model.loadedSelection
    val shownCount = model.books.size + model.series.size
    Column {
        BookChips(model)
        UpdatingBar(isUpdating = model.selection != shown, label = "Updating titles")
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                shownCount > 0 -> PagedGrid(
                    selection = shown,
                    itemCount = shownCount,
                    paging = model.paging,
                    onLoadMore = model.onLoadMore,
                    letters = model.letters,
                    onJumpTo = model.onJumpTo,
                ) {
                    bookItems(model.books, onBookClick)
                    seriesItems(model.series, onSeriesClick)
                }

                shown.showsSeries -> EmptyState("None of these books belongs to a series.", MediaKind.BOOK.icon)

                shown.query.filterCount > 0 -> NoMatches(onClear = { model.changeQuery(model.selection.query.withoutFilters()) })

                else -> EmptyLibrary(model.library.mediaKind, model.onRefresh)
            }
            MessageBar(
                message = model.message,
                onDismiss = model.onMessageShown,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
            )
        }
    }
}

private fun BookLibraryScreenModel.Loaded.changeQuery(query: LibraryQuery) = onSelectionChange(selection.copy(query = query))

@Composable
private fun BookActions(model: BookLibraryScreenModel.Loaded) {
    val selection = model.selection
    if (selection.showsSeries) {
        NameOrderButton(selection.isSeriesDescending) { model.onSelectionChange(selection.copy(isSeriesDescending = it)) }
        return
    }
    SortButton(ALBUM_SORTS.map { it to it.bookLabel }, selection.query, model::changeQuery)
    FilterButton(
        query = selection.query,
        filters = model.filters,
        resultLabel = model.countLabel.takeIf { selection == model.loadedSelection },
        onQueryChange = model::changeQuery,
    )
}

/** What is listed, and how it is filtered. */
@Composable
private fun BookChips(model: BookLibraryScreenModel.Loaded) {
    val selection = model.selection
    ChipRow {
        listOf("Books" to false, "Series" to true).forEach { (label, showsSeries) ->
            ChoiceChip(label, isSelected = selection.showsSeries == showsSeries, onClick = {
                model.onSelectionChange(selection.copy(showsSeries = showsSeries))
            })
        }
        if (!selection.showsSeries) FilterChips(selection.query, model.filters, onQueryChange = model::changeQuery)
    }
}

@Composable
internal fun BookSeriesScreen(
    model: BookSeriesScreenModel,
    onBookClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = model.state
    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title = model.name,
            onBackClick = onBackClick,
            subtitle = (state as? MusicState.Loaded)?.run { bookCountLabel(content.total) },
        )
        when (state) {
            is MusicState.Loaded -> CoverGrid {
                bookItems(state.content.books, onBookClick, subtitle = { book -> book.number?.let { "Number $it" } })
            }

            is MusicState.LoadingFailed -> ErrorState("Couldn't load this series.", state.onRetry)

            MusicState.Loading -> LoadingCovers(POSTER_ASPECT_RATIO)

            MusicState.NotFound -> EmptyState(
                message = "This series isn't in your library anymore.",
                icon = MediaKind.BOOK.icon,
                actionLabel = "Go back",
                onAction = onBackClick,
            )
        }
    }
}
