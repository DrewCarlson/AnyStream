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
package anystream.ui.audiobook

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.presentation.audiobook.AudiobookGroup
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookLibraryScreenModel
import anystream.presentation.audiobook.AudiobookSelection
import anystream.presentation.audiobook.AudiobookSort
import anystream.presentation.audiobook.AudiobookView
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.bookCountLabel
import anystream.presentation.audiobook.byAuthor
import anystream.presentation.audiobook.bySeries
import anystream.presentation.audiobook.find
import anystream.presentation.audiobook.mediaState
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.audiobook.sortedBooks
import anystream.presentation.music.MusicState
import anystream.ui.components.BottomSheet
import anystream.ui.components.PosterCard
import anystream.ui.components.ScreenHeader
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.StatusScreen
import anystream.ui.media.ChoiceChip
import anystream.ui.media.ChoiceGroup
import anystream.ui.music.CoverGrid

/** All audiobooks of a library, or those of an author or a series. */
@Composable
internal fun AudiobookLibraryScreen(
    model: AudiobookLibraryScreenModel,
    onBookClick: (MetadataId) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val books = (model.state as? MusicState.Loaded)?.content?.books
    val group = remember(books, model.group) { model.group?.let { books?.find(it) } }
    val count = if (model.group == null) books?.size else group?.books?.size
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = model.title, onBackClick = onBackClick) {
            Text(
                text = count?.let(::bookCountLabel).orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryLabelColor,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        when (val state = model.state) {
            MusicState.Loading -> StatusScreen()

            is MusicState.LoadingFailed -> StatusScreen(message = "Couldn't load this library.", onRetry = state.onRetry)

            MusicState.NotFound -> StatusScreen(message = "You can't open this library anymore.")

            is MusicState.Loaded -> when {
                model.group != null && group == null -> StatusScreen(message = "These books aren't in your library anymore.")
                group != null -> CoverGrid { bookItems(group.books, onBookClick) { it.year?.toString() ?: it.authorNames } }
                state.content.books.isEmpty() -> StatusScreen(message = "This library is empty.")
                else -> AllBooks(model, state.content.books, onBookClick, onGroupClick)
            }
        }
    }
}

@Composable
private fun AllBooks(
    model: AudiobookLibraryScreenModel,
    books: List<Audiobook>,
    onBookClick: (MetadataId) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
) {
    val selection = model.selection

    fun openGroup(name: String) = onGroupClick(AudiobookGroupKey(model.libraryId, name, isSeries = selection.view == AudiobookView.SERIES))
    Column {
        ViewControls(selection, model.onSelectionChange)
        when (selection.view) {
            AudiobookView.BOOKS -> {
                val sorted = remember(books, selection.sort) { books.sortedBooks(selection.sort) }
                // Another order starts at the top.
                val gridState = key(selection.sort) { rememberLazyGridState() }
                CoverGrid(state = gridState) { bookItems(sorted, onBookClick, Audiobook::authorNames) }
            }

            AudiobookView.AUTHORS -> {
                val authors = remember(books) { books.byAuthor() }
                CoverGrid { groupItems(authors, "Open author", ::openGroup) }
            }

            AudiobookView.SERIES -> {
                val series = remember(books) { books.bySeries() }
                if (series.isEmpty()) {
                    StatusScreen(message = "None of these books belong to a series.")
                } else {
                    CoverGrid { groupItems(series, "Open series", ::openGroup) }
                }
            }
        }
    }
}

@Composable
private fun ViewControls(
    selection: AudiobookSelection,
    onSelectionChange: (AudiobookSelection) -> Unit,
) {
    var isSheetOpen by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .focusRestorer()
            .focusGroup()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AudiobookView.entries.forEach { view ->
            ChoiceChip(view.label, isSelected = view == selection.view, onClick = { onSelectionChange(selection.copy(view = view)) })
        }
        if (selection.view == AudiobookView.BOOKS) {
            ChoiceChip(
                label = selection.sort.label,
                isSelected = false,
                icon = Icons.AutoMirrored.Filled.Sort,
                description = "Sorted by ${selection.sort.label}",
                onClick = { isSheetOpen = true },
            )
        }
    }
    if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                ChoiceGroup(
                    title = "Sort by",
                    options = AudiobookSort.entries.map { it to it.label },
                    selected = selection.sort,
                    takesFocus = true,
                    onSelect = {
                        isSheetOpen = false
                        onSelectionChange(selection.copy(sort = it))
                    },
                )
            }
        }
    }
}

private fun LazyGridScope.bookItems(
    books: List<Audiobook>,
    onBookClick: (MetadataId) -> Unit,
    subtitle: (Audiobook) -> String,
) = itemsIndexed(books, key = { _, book -> book.id.value }) { index, book ->
    PosterCard(
        title = book.title,
        mediaId = book.coverId ?: book.id,
        onClick = { onBookClick(book.id) },
        onPlayClick = null,
        onClickLabel = "Open audiobook",
        aspectRatio = 1f,
        width = Dp.Unspecified,
        isFirst = index == 0,
        subtitle = listOfNotNull(subtitle(book).ifEmpty { null }, book.seriesLabel).joinToString(" · "),
        state = book.mediaState,
        modifier = Modifier.animateItem(),
    )
}

private fun LazyGridScope.groupItems(
    groups: List<AudiobookGroup>,
    clickLabel: String,
    onClick: (name: String) -> Unit,
) = itemsIndexed(groups, key = { _, group -> group.name }) { index, group ->
    PosterCard(
        title = group.name,
        mediaId = group.books.firstNotNullOfOrNull(Audiobook::coverId) ?: group.books.first().id,
        onClick = { onClick(group.name) },
        onPlayClick = null,
        onClickLabel = clickLabel,
        aspectRatio = 1f,
        width = Dp.Unspecified,
        isFirst = index == 0,
        subtitle = bookCountLabel(group.books.size),
        modifier = Modifier.animateItem(),
    )
}
