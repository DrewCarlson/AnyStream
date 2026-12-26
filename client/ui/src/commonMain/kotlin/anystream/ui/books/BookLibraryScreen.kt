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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.presentation.books.BookLibraryScreenModel
import anystream.presentation.books.BookSeriesScreenModel
import anystream.presentation.books.bookCountLabel
import anystream.presentation.books.bookLabel
import anystream.presentation.books.bookSorts
import anystream.presentation.library.filterCount
import anystream.presentation.library.withoutFilters
import anystream.presentation.music.MusicState
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.RefreshBox
import anystream.ui.components.RefreshButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.UpdatingBar
import anystream.ui.components.icon
import anystream.ui.media.ActiveFilters
import anystream.ui.media.ChipRow
import anystream.ui.media.EmptyLibrary
import anystream.ui.media.LibraryFailure
import anystream.ui.media.LibraryHeader
import anystream.ui.media.LibraryLink
import anystream.ui.media.LibraryStateContent
import anystream.ui.media.LinkChip
import anystream.ui.media.LinkChips
import anystream.ui.media.NameOrderButton
import anystream.ui.media.NoMatches
import anystream.ui.media.TitleOptionsButton
import anystream.ui.music.CoverGrid
import anystream.ui.music.LoadingCovers
import anystream.ui.music.PagedGrid
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * @param onBackClick null for the root of a tab.
 * @param libraries all of them, to switch to another one.
 * @param links other pages to open from here.
 */
@Composable
internal fun BookLibraryScreen(
    model: BookLibraryScreenModel,
    onBookClick: (MetadataId) -> Unit,
    onSeriesClick: (LibraryId, name: String) -> Unit,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    libraries: List<Library> = emptyList(),
    onSwitchLibrary: (LibraryId) -> Unit = {},
    links: List<LibraryLink> = emptyList(),
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
) {
    val loaded = model as? BookLibraryScreenModel.Loaded
    Column(modifier.fillMaxSize()) {
        LibraryHeader(
            title = loaded?.library?.name.orEmpty(),
            libraryId = loaded?.library?.id,
            libraries = libraries,
            onSwitchLibrary = onSwitchLibrary,
            onBackClick = onBackClick,
            subtitle = loaded?.countLabel,
        ) {
            if (loaded != null) {
                RefreshButton(loaded.isRefreshing, loaded.onRefresh)
                BookActions(loaded)
            }
        }
        BookChips(loaded, links)
        LibraryStateContent(model) { targetState ->
            when (targetState) {
                is BookLibraryScreenModel.Loaded -> BookLibrary(targetState, onBookClick, scrollToTopRequests) {
                    onSeriesClick(targetState.library.id, it)
                }

                BookLibraryScreenModel.Loading -> LoadingCovers(POSTER_ASPECT_RATIO, windowSize.minGridPosterWidth, hasLetters = true)

                is BookLibraryScreenModel.LoadingFailed -> LibraryFailure(targetState.onRetry)
            }
        }
    }
}

@Composable
private fun BookLibrary(
    model: BookLibraryScreenModel.Loaded,
    onBookClick: (MetadataId) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    onSeriesClick: (name: String) -> Unit,
) {
    val shown = model.loadedSelection
    val shownCount = model.books.size + model.series.size
    Column {
        UpdatingBar(isUpdating = model.selection != shown, label = "Updating titles")
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                shownCount > 0 -> PagedGrid(
                    selection = shown,
                    itemCount = shownCount,
                    paging = model.paging,
                    onLoadMore = model.onLoadMore,
                    minCardWidth = windowSize.minGridPosterWidth,
                    letters = model.letters,
                    onJumpTo = model.onJumpTo,
                    scrollToTopRequests = scrollToTopRequests,
                ) {
                    bookItems(model.books, onBookClick, model.marks)
                    seriesItems(model.series, onSeriesClick)
                }

                shown.showsSeries -> EmptyState("None of these books are part of a series.", MediaKind.BOOK.icon)

                shown.query.filterCount > 0 -> NoMatches(onClear = { model.changeQuery(model.selection.query.withoutFilters()) })

                else -> EmptyLibrary(model.library.mediaKind, model.onRefresh)
            }
            if (model.message == null) BookMessage(model.marks) else BookMessage(model.message, model.onMessageShown)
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
    TitleOptionsButton(
        query = selection.query,
        sorts = model.filters.bookSorts().map { it to it.bookLabel },
        filters = model.filters,
        hasWatched = model.filters.hasMoreFilters,
        mediaKind = MediaKind.BOOK,
        resultLabel = model.countLabel.takeIf { selection == model.loadedSelection },
        onQueryChange = model::changeQuery,
    )
}

/** What is listed, and how it is filtered. */
@Composable
private fun BookChips(
    model: BookLibraryScreenModel.Loaded?,
    links: List<LibraryLink>,
) {
    if (model == null) {
        LinkChips(links)
        return
    }
    val selection = model.selection
    ChipRow {
        listOf("Books" to false, "Series" to true).forEach { (label, showsSeries) ->
            ChoiceChip(label, isSelected = selection.showsSeries == showsSeries, onClick = {
                model.onSelectionChange(selection.copy(showsSeries = showsSeries))
            })
        }
        links.forEach { LinkChip(it.label, it.icon, it.onClick) }
    }
    if (!selection.showsSeries) {
        ActiveFilters(
            query = selection.query,
            filters = model.filters,
            onQueryChange = model::changeQuery,
            hasWatched = model.filters.hasMoreFilters,
            mediaKind = MediaKind.BOOK,
        )
    }
}

@Composable
internal fun BookSeriesScreen(
    model: BookSeriesScreenModel,
    onBookClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) = Box(modifier) {
    val state = model.state
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = model.name,
            onBackClick = onBackClick,
            subtitle = (state as? MusicState.Loaded)?.run { bookCountLabel(content.total) },
        )
        when (state) {
            is MusicState.Loaded -> CoverGrid(minCardWidth = windowSize.minGridPosterWidth) {
                bookItems(state.content.books, onBookClick, model.marks, subtitle = { book -> book.number?.let { "Number $it" } })
            }

            is MusicState.LoadingFailed -> ErrorState("Couldn't load this series.", state.onRetry)

            MusicState.Loading -> LoadingCovers(POSTER_ASPECT_RATIO, windowSize.minGridPosterWidth)

            MusicState.NotFound -> EmptyState(
                message = "This series isn't in your library anymore.",
                icon = MediaKind.BOOK.icon,
                actionLabel = "Go back",
                onAction = onBackClick,
            )
        }
    }
    BookMessage(model.marks)
}
