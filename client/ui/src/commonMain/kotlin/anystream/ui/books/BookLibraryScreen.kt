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
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MetadataId
import anystream.presentation.books.BookLibraryScreenModel
import anystream.presentation.books.BookSeriesScreenModel
import anystream.presentation.books.bookCountLabel
import anystream.presentation.books.bookLabel
import anystream.presentation.library.directionLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.isDescending
import anystream.presentation.library.withoutFilters
import anystream.presentation.music.MusicState
import anystream.ui.components.BottomSheet
import anystream.ui.components.MessageBar
import anystream.ui.components.RefreshBox
import anystream.ui.components.ScreenHeader
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.ChoiceChip
import anystream.ui.music.CoverGrid
import anystream.ui.music.FilterChips
import anystream.ui.music.PagedCovers
import anystream.ui.music.QuerySheet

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
        ScreenHeader(title = loaded?.library?.name.orEmpty(), onBackClick = onBackClick) {
            if (loaded != null) CountLabel(loaded.countLabel)
        }
        // Updates of the same kind of content must not reset the scroll position.
        AnimatedContent(targetState = model, contentKey = { it::class }) { targetState ->
            when (targetState) {
                is BookLibraryScreenModel.Loaded -> BookLibrary(targetState, onBookClick) { onSeriesClick(targetState.library.id, it) }

                BookLibraryScreenModel.Loading -> StatusScreen()

                is BookLibraryScreenModel.LoadingFailed -> StatusScreen(
                    message = "Couldn't load this library.",
                    onRetry = targetState.onRetry,
                )
            }
        }
    }
}

@Composable
private fun CountLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = SecondaryLabelColor,
        maxLines = 1,
        modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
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
        BookControls(model)
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (model.selection != shown) {
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Updating titles" })
            }
        }
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                shownCount > 0 -> PagedCovers(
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

                shown.showsSeries -> StatusScreen(message = "None of the books belongs to a series.")

                shown.query.filterCount > 0 -> StatusScreen(
                    message = "Nothing matches these filters.",
                    actionLabel = "Clear filters",
                    onRetry = { model.changeQuery(model.selection.query.withoutFilters()) },
                )

                else -> StatusScreen(message = "This library is empty.")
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

/** Shows how the library is sorted and filtered, and opens a sheet to change it. */
@Composable
private fun BookControls(model: BookLibraryScreenModel.Loaded) {
    val selection = model.selection
    val query = selection.query
    var isSheetOpen by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .focusRestorer()
            .focusGroup()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf("Books" to false, "Series" to true).forEach { (label, showsSeries) ->
            ChoiceChip(label, isSelected = selection.showsSeries == showsSeries, onClick = {
                model.onSelectionChange(selection.copy(showsSeries = showsSeries))
            })
        }
        val order = if (selection.showsSeries) {
            if (selection.isSeriesDescending) "Z to A" else "A to Z"
        } else {
            "${query.sort.bookLabel}: ${query.sort.directionLabel(query.isDescending)}"
        }
        ChoiceChip(
            label = order,
            isSelected = false,
            icon = Icons.AutoMirrored.Filled.Sort,
            description = "Sorted by $order",
            onClick = {
                if (selection.showsSeries) {
                    model.onSelectionChange(selection.copy(isSeriesDescending = !selection.isSeriesDescending))
                } else {
                    isSheetOpen = true
                }
            },
        )
        if (!selection.showsSeries) FilterChips(query, model.filters, onQueryChange = model::changeQuery)
    }
    if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) {
            QuerySheet(
                query = query,
                filters = model.filters,
                onQueryChange = model::changeQuery,
                doneLabel = if (selection == model.loadedSelection) "Show ${model.countLabel}" else "Show",
                onDone = { isSheetOpen = false },
                sortLabel = { it.bookLabel },
            )
        }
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
        ScreenHeader(title = model.name, onBackClick = onBackClick) {
            if (state is MusicState.Loaded) CountLabel(bookCountLabel(state.content.total))
        }
        when (state) {
            is MusicState.Loaded -> CoverGrid {
                bookItems(state.content.books, onBookClick, subtitle = { book -> book.number?.let { "Number $it" } })
            }

            is MusicState.LoadingFailed -> StatusScreen(message = "Couldn't load this series.", onRetry = state.onRetry)

            MusicState.Loading -> StatusScreen()

            MusicState.NotFound -> StatusScreen(message = "This series isn't in your library anymore.")
        }
    }
}
