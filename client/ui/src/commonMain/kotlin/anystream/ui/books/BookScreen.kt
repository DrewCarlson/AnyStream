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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.progressLabel
import anystream.presentation.books.seriesLabel
import anystream.presentation.books.summary
import anystream.presentation.downloads.formatBytes
import anystream.ui.components.MessageBar
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SectionHeader
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.music.CoverHeader
import anystream.ui.music.CoverPageSkeleton
import anystream.ui.music.HeaderButton
import anystream.ui.music.HeaderLink
import anystream.ui.music.MusicDetails
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.windowSize

/** What can't be read here is given to another app. */
@Composable
internal fun BookScreen(
    model: BookScreenModel,
    onReadClick: (MetadataId, MediaLinkId) -> Unit,
    onSeriesClick: (LibraryId, name: String) -> Unit,
    onBookClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val showsEpub = epubContent() != null
    val canRead = { file: BookFile -> file.format == BookFormat.COMIC || (file.format == BookFormat.EPUB && showsEpub) }
    Box(modifier) {
        MusicDetails(
            state = model.state,
            name = "book",
            onBackClick = onBackClick,
            loading = { CoverPageSkeleton(POSTER_ASPECT_RATIO) },
        ) { content ->
            val onOutsideClick = { file: BookFile -> model.onOpenFile(file.mediaLinkId, uriHandler::openUri) }
            val onFileClick = { file: BookFile ->
                if (canRead(file)) onReadClick(content.book.id, file.mediaLinkId) else onOutsideClick(file)
            }
            LazyColumn(
                modifier = Modifier.contentWidth(),
                contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
            ) {
                item(key = "book") {
                    BookHeader(content, canRead, onFileClick, onSeriesClick, model.onFinishedChange)
                }
                if (content.description.isNotEmpty()) {
                    item(key = "description") {
                        Text(content.description, Modifier.scrollsWithKeys().padding(horizontal = screenMargin, vertical = Space.xs))
                    }
                }
                item(key = "files") { SectionHeader("Files") }
                items(content.files, key = { it.mediaLinkId.value }) { file ->
                    FileRow(file, canRead(file), onClick = { onFileClick(file) }, onOutsideClick = { onOutsideClick(file) })
                }
                aboutAuthors(content.aboutAuthors, content.detailsUrl)
                if (content.series.size > 1) {
                    item(key = "series") { SectionHeader("More of ${content.book.series.orEmpty()}") }
                    item(key = "series books") {
                        val size = windowSize
                        LazyRow(
                            modifier = Modifier.focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
                            contentPadding = PaddingValues(start = screenMargin, end = screenEndMargin),
                        ) {
                            items(content.series, key = { it.id.value }) { book ->
                                BookCard(
                                    book = book,
                                    onClick = onBookClick,
                                    width = size.posterWidth,
                                    subtitle = book.number?.let { "Number $it" },
                                )
                            }
                        }
                    }
                }
            }
        }
        MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
    }
}

@Composable
private fun BookHeader(
    content: BookResponse,
    canRead: (BookFile) -> Boolean,
    onFileClick: (BookFile) -> Unit,
    onSeriesClick: (LibraryId, name: String) -> Unit,
    onFinishedChange: (Boolean) -> Unit,
) {
    val book = content.book
    CoverHeader(book.coverId, book.title, coverRatio = POSTER_ASPECT_RATIO) { textAlign ->
        book.author?.let { Text(it, style = MaterialTheme.typography.titleLarge, textAlign = textAlign) }
        val series = book.series
        val libraryId = content.libraryId
        if (series != null && libraryId != null) {
            HeaderLink(book.seriesLabel.orEmpty(), onClick = { onSeriesClick(libraryId, series) })
        }
        val facts = listOfNotNull(content.summary().ifEmpty { null }, book.progressLabel).joinToString(" · ")
        Text(facts, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
        Row(
            modifier = Modifier.padding(top = Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The one that was read last, or else the best one.
            val file = content.files.find { it.mediaLinkId == book.progress?.mediaLinkId } ?: content.files.firstOrNull()
            if (file != null) {
                val canReadFile = canRead(file)
                val isStarted = book.progress?.isFinished == false
                HeaderButton(
                    label = if (!canReadFile) {
                        "Open in another app"
                    } else if (isStarted) {
                        "Continue"
                    } else {
                        "Read"
                    },
                    icon = if (canReadFile) Icons.AutoMirrored.Rounded.MenuBook else Icons.AutoMirrored.Rounded.OpenInNew,
                    onClick = { onFileClick(file) },
                )
            }
            val isFinished = book.progress?.isFinished == true
            RoundIconButton(
                icon = if (isFinished) Icons.Rounded.CheckCircle else Icons.Outlined.CheckCircle,
                label = if (isFinished) "Mark as unread" else "Mark as read",
                onClick = { onFinishedChange(!isFinished) },
                isFirst = file == null,
            )
        }
    }
}

@Composable
private fun FileRow(
    file: BookFile,
    canRead: Boolean,
    onClick: () -> Unit,
    onOutsideClick: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .keepsFocus()
                .clickable(onClickLabel = if (canRead) "Read" else "Open in another app", role = Role.Button, onClick = onClick)
                .heightIn(min = 48.dp)
                .padding(horizontal = screenMargin, vertical = Space.xs),
        ) {
            Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(file.summary(), file.sizeBytes?.let(::formatBytes)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryTextColor,
            )
        }
        // Opening another file already gives it to an app.
        if (canRead) {
            val isComic = file.format == BookFormat.COMIC
            RoundIconButton(
                icon = if (isComic) Icons.Rounded.Download else Icons.AutoMirrored.Rounded.OpenInNew,
                label = if (isComic) "Download ${file.name}" else "Open ${file.name} in another app",
                onClick = onOutsideClick,
                modifier = Modifier.padding(end = Space.xs),
                isFilled = false,
            )
        }
    }
}
