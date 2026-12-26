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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.presentation.audiobook.AudiobookGroup
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookLibraryScreenModel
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
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.PosterCard
import anystream.ui.components.icon
import anystream.ui.media.ChipRow
import anystream.ui.media.EmptyLibrary
import anystream.ui.media.LibraryFailure
import anystream.ui.media.LibraryHeader
import anystream.ui.media.LibraryLink
import anystream.ui.media.LibraryStateContent
import anystream.ui.media.LinkChip
import anystream.ui.media.SortButton
import anystream.ui.music.CoverGrid
import anystream.ui.music.LoadingCovers
import anystream.ui.music.ScrollToTopEffect
import anystream.ui.music.cardMotion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * All audiobooks of a library, or those of an author or a series.
 *
 * @param onBackClick null for the root of a tab.
 * @param libraries all of them, to switch to another one.
 * @param links other pages to open from here.
 */
@Composable
internal fun AudiobookLibraryScreen(
    model: AudiobookLibraryScreenModel,
    onBookClick: (MetadataId) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
    onPodcastsClick: () -> Unit,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    libraries: List<Library> = emptyList(),
    onSwitchLibrary: (LibraryId) -> Unit = {},
    links: List<LibraryLink> = emptyList(),
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
) {
    val books = (model.state as? MusicState.Loaded)?.content?.books
    val group = remember(books, model.group) { model.group?.let { books?.find(it) } }
    val count = if (model.group == null) books?.size else group?.books?.size
    val hasBooks = !books.isNullOrEmpty()
    Column(modifier.fillMaxSize()) {
        LibraryHeader(
            title = model.title,
            // A group is a page below its library.
            libraryId = model.libraryId.takeIf { model.group == null },
            libraries = libraries,
            onSwitchLibrary = onSwitchLibrary,
            onBackClick = onBackClick,
            subtitle = count?.let(::bookCountLabel),
        ) {
            val selection = model.selection
            if (model.group == null && hasBooks && selection.view == AudiobookView.BOOKS) {
                SortButton(
                    title = "Sort by",
                    options = AudiobookSort.entries.map { it to it.label },
                    selected = selection.sort,
                    onSelect = { model.onSelectionChange(selection.copy(sort = it)) },
                )
            }
        }
        if (model.group == null) {
            AudiobookChips(
                model = model.takeIf { hasBooks },
                links = listOf(LibraryLink("Podcasts", Icons.Rounded.Podcasts, onPodcastsClick)) + links,
            )
        }
        LibraryStateContent(model.state) { state ->
            when (state) {
                MusicState.Loading -> LoadingCovers()

                is MusicState.LoadingFailed -> LibraryFailure(state.onRetry)

                MusicState.NotFound -> GoneBooks("This library isn't available anymore.", onBackClick)

                is MusicState.Loaded -> when {
                    model.group != null && group == null -> GoneBooks("These books aren't in your library anymore.", onBackClick)
                    group != null -> CoverGrid { bookItems(group.books, onBookClick) { it.year?.toString() ?: it.authorNames } }
                    state.content.books.isEmpty() -> EmptyLibrary(MediaKind.AUDIOBOOK)
                    else -> AllBooks(model, state.content.books, onBookClick, onGroupClick, scrollToTopRequests)
                }
            }
        }
    }
}

@Composable
private fun GoneBooks(
    message: String,
    onBackClick: (() -> Unit)?,
) = EmptyState(message, MediaKind.AUDIOBOOK.icon, actionLabel = "Go back", onAction = onBackClick)

/**
 * What is listed, and the other pages.
 *
 * @param model null when there is nothing to list.
 */
@Composable
private fun AudiobookChips(
    model: AudiobookLibraryScreenModel?,
    links: List<LibraryLink>,
) {
    ChipRow {
        if (model != null) {
            AudiobookView.entries.forEach { view ->
                ChoiceChip(view.label, isSelected = view == model.selection.view, onClick = {
                    model.onSelectionChange(model.selection.copy(view = view))
                })
            }
        }
        links.forEach { LinkChip(it.label, it.icon, it.onClick) }
    }
}

@Composable
private fun AllBooks(
    model: AudiobookLibraryScreenModel,
    books: List<Audiobook>,
    onBookClick: (MetadataId) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
    scrollToTopRequests: Flow<Unit>,
) {
    val selection = model.selection
    // Another view or order starts at the top.
    val gridState = key(selection) { rememberLazyGridState() }
    ScrollToTopEffect(gridState, scrollToTopRequests)

    fun openGroup(name: String) = onGroupClick(AudiobookGroupKey(model.libraryId, name, isSeries = selection.view == AudiobookView.SERIES))
    when (selection.view) {
        AudiobookView.BOOKS -> {
            val sorted = remember(books, selection.sort) { books.sortedBooks(selection.sort) }
            CoverGrid(state = gridState) { bookItems(sorted, onBookClick, Audiobook::authorNames) }
        }

        AudiobookView.AUTHORS -> {
            val authors = remember(books) { books.byAuthor() }
            CoverGrid(state = gridState) { groupItems(authors, "Open author", ::openGroup) }
        }

        AudiobookView.SERIES -> {
            val series = remember(books) { books.bySeries() }
            if (series.isEmpty()) {
                EmptyState("None of these books are part of a series.", MediaKind.AUDIOBOOK.icon)
            } else {
                CoverGrid(state = gridState) { groupItems(series, "Open series", ::openGroup) }
            }
        }
    }
}

private fun LazyGridScope.bookItems(
    books: List<Audiobook>,
    onBookClick: (MetadataId) -> Unit,
    subtitle: (Audiobook) -> String,
) = itemsIndexed(books, key = { _, book -> book.id.value }, contentType = { _, _ -> "card" }) { index, book ->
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
        modifier = Modifier.cardMotion(),
    )
}

private fun LazyGridScope.groupItems(
    groups: List<AudiobookGroup>,
    clickLabel: String,
    onClick: (name: String) -> Unit,
) = itemsIndexed(groups, key = { _, group -> group.name }, contentType = { _, _ -> "card" }) { index, group ->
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
        modifier = Modifier.cardMotion(),
    )
}
