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
package anystream.ui.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.presentation.library.Paging
import anystream.presentation.library.directionLabel
import anystream.presentation.library.isDescending
import anystream.presentation.library.label
import anystream.presentation.music.ALBUM_SORTS
import anystream.ui.media.ChoiceGroup
import anystream.ui.media.LetterGrid
import anystream.ui.media.OptionalChoiceGroup
import anystream.ui.media.RemovableChip

/** More are loaded before this many covers are left to scroll to. */
private const val PREFETCH_DISTANCE = 40

/** Loads more while scrolling to the end. See [LetterGrid] for the parameters. */
@Composable
internal fun PagedCovers(
    selection: Any,
    itemCount: Int,
    paging: Paging,
    onLoadMore: () -> Unit,
    letters: Map<String, Int>,
    onJumpTo: (offset: Int) -> Unit,
    items: LazyGridScope.() -> Unit,
) = LetterGrid(selection, letters, onJumpTo, itemCount, paging) { gridState, modifier ->
    val isNearEnd by remember(gridState) {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= layout.totalItemsCount - PREFETCH_DISTANCE
        }
    }
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(isNearEnd, paging, itemCount) {
        if (isNearEnd && paging == Paging.READY) currentOnLoadMore()
    }
    CoverGrid(modifier, gridState) {
        items()
        if (paging != Paging.COMPLETE) {
            item(key = "paging", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    if (paging == Paging.FAILED) {
                        TextButton(onClick = onLoadMore) { Text("Couldn't load more. Retry") }
                    } else {
                        CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading more titles" })
                    }
                }
            }
        }
    }
}

/** The filters of [query], which are removed by pressing them. */
@Composable
internal fun FilterChips(
    query: LibraryQuery,
    filters: LibraryFilters,
    onQueryChange: (LibraryQuery) -> Unit,
) {
    query.genre?.let { id ->
        RemovableChip(filters.genres.firstOrNull { it.id == id }?.name ?: "Genre") { onQueryChange(query.copy(genre = null)) }
    }
    query.decade?.let { decade -> RemovableChip("${decade}s") { onQueryChange(query.copy(decade = null)) } }
}

/** Every choice is applied at once, the button only leads back to the result. */
@Composable
internal fun QuerySheet(
    query: LibraryQuery,
    filters: LibraryFilters,
    onQueryChange: (LibraryQuery) -> Unit,
    doneLabel: String,
    onDone: () -> Unit,
    sortLabel: (LibrarySort) -> String = { it.label },
) {
    val isUsuallyDescending = LibraryQuery(query.sort).isDescending
    Column(
        modifier = Modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ChoiceGroup(
            title = "Sort by",
            options = ALBUM_SORTS.map { it to sortLabel(it) },
            selected = query.sort,
            takesFocus = true,
            onSelect = { onQueryChange(query.copy(sort = it, descending = null)) },
        )
        ChoiceGroup(
            title = "Order",
            options = listOf(isUsuallyDescending, !isUsuallyDescending).map { it to query.sort.directionLabel(it) },
            selected = query.isDescending,
            onSelect = { onQueryChange(query.copy(descending = it)) },
        )
        OptionalChoiceGroup(
            title = "Genre",
            options = filters.genres.map { it.id to it.name },
            selected = query.genre,
            onSelect = { onQueryChange(query.copy(genre = it)) },
        )
        OptionalChoiceGroup(
            title = "Decade",
            options = filters.decades
                .sortedDescending()
                .map { it to "${it}s" },
            selected = query.decade,
            onSelect = { onQueryChange(query.copy(decade = it)) },
        )
        TextButton(onClick = onDone, modifier = Modifier.align(Alignment.End)) { Text(doneLabel) }
    }
}
