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

import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.BookSeries
import anystream.presentation.books.BookMarks
import anystream.presentation.books.bookCountLabel
import anystream.presentation.books.mediaState
import anystream.presentation.books.progressLabel
import anystream.ui.components.PosterCard
import anystream.ui.music.cardMotion

@Composable
internal fun BookCard(
    book: Book,
    onClick: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dp.Unspecified,
    isFirst: Boolean = false,
    subtitle: String? = book.author ?: book.series,
    /** Null for a card without a menu. */
    marks: BookMarks? = null,
) {
    var isMenuOpen by remember { mutableStateOf(false) }
    PosterCard(
        title = book.title,
        mediaId = book.coverId ?: book.id,
        onClick = { onClick(book.id) },
        onPlayClick = null,
        onClickLabel = "Open book",
        width = width,
        isFirst = isFirst,
        subtitle = subtitle,
        state = book.mediaState,
        stateDescription = book.progressLabel,
        onMenuClick = { isMenuOpen = true }.takeIf { marks != null },
        modifier = modifier,
    )
    if (marks != null && isMenuOpen) {
        BookMarksSheet(
            title = book.title,
            state = book.mediaState,
            isAudiobook = false,
            onChange = { marks.onChange(book.id, it) },
            onDismiss = { isMenuOpen = false },
        )
    }
}

/** @param subtitle of a book, the author unless it says something else. */
internal fun LazyGridScope.bookItems(
    books: List<Book>,
    onBookClick: (MetadataId) -> Unit,
    marks: BookMarks? = null,
    subtitle: (Book) -> String? = { it.author ?: it.series },
) = itemsIndexed(books, key = { _, book -> book.id.value }, contentType = { _, _ -> "card" }) { index, book ->
    BookCard(book, onBookClick, Modifier.cardMotion(), isFirst = index == 0, subtitle = subtitle(book), marks = marks)
}

internal fun LazyGridScope.seriesItems(
    series: List<BookSeries>,
    onSeriesClick: (name: String) -> Unit,
) = itemsIndexed(series, key = { _, series -> series.name }, contentType = { _, _ -> "card" }) { index, item ->
    PosterCard(
        title = item.name,
        // Without a cover there is no image for this id either, which shows the name instead.
        mediaId = item.coverId ?: MetadataId(item.name),
        onClick = { onSeriesClick(item.name) },
        onPlayClick = null,
        onClickLabel = "Open series",
        width = Dp.Unspecified,
        isFirst = index == 0,
        subtitle = bookCountLabel(item.bookCount),
        modifier = Modifier.cardMotion(),
    )
}
