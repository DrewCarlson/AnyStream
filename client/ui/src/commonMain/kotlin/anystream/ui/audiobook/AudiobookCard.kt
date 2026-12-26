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
package anystream.ui.audiobook

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.presentation.audiobook.mediaState
import anystream.presentation.audiobook.progressLabel
import anystream.presentation.books.BookMarks
import anystream.ui.books.BookMarksSheet
import anystream.ui.components.PosterCard

/** @param marks null for a card without a menu, also for the book in the player, which would store its own position again. */
@Composable
internal fun AudiobookCard(
    book: Audiobook,
    onClick: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dp.Unspecified,
    isFirst: Boolean = false,
    subtitle: String? = null,
    marks: BookMarks? = null,
) {
    var isMenuOpen by remember { mutableStateOf(false) }
    PosterCard(
        title = book.title,
        mediaId = book.coverId ?: book.id,
        onClick = { onClick(book.id) },
        onPlayClick = null,
        onClickLabel = "Open audiobook",
        aspectRatio = 1f,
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
            isAudiobook = true,
            onChange = { marks.onChange(book.id, it) },
            onDismiss = { isMenuOpen = false },
        )
    }
}
