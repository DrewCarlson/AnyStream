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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import anystream.ui.components.MediaImage
import anystream.ui.components.MessageBar
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.music.MusicDetails
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocus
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
        MusicDetails(model.state, "book", onBackClick) { content ->
            val onOutsideClick = { file: BookFile -> model.onOpenFile(file.mediaLinkId, uriHandler::openUri) }
            val onFileClick = { file: BookFile ->
                if (canRead(file)) onReadClick(content.book.id, file.mediaLinkId) else onOutsideClick(file)
            }
            LazyColumn(
                modifier = Modifier.contentWidth(),
                contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight()),
            ) {
                item(key = "book") {
                    BookHeader(content, canRead, onFileClick, onSeriesClick, model.onFinishedChange)
                }
                if (content.description.isNotEmpty()) {
                    item(key = "description") {
                        Text(content.description, Modifier.scrollsWithKeys().padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }
                item(key = "files") { SectionTitle("Files") }
                items(content.files, key = { it.mediaLinkId.value }) { file ->
                    FileRow(file, canRead(file), onClick = { onFileClick(file) }, onOutsideClick = { onOutsideClick(file) })
                }
                if (content.series.size > 1) {
                    item(key = "series") { SectionTitle("More of ${content.book.series.orEmpty()}") }
                    item(key = "series books") {
                        val size = windowSize
                        LazyRow(
                            modifier = Modifier.focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
                            contentPadding = PaddingValues(horizontal = 16.dp),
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
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
    )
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
    val images = LocalImageProvider.current
    FlowRow(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        MediaImage(
            urls = remember(book.coverId) { listOfNotNull(book.coverId?.let { images.url("poster", it, 600) }) },
            title = "",
            modifier = Modifier.size(160.dp, 240.dp).clip(RoundedCornerShape(6.dp)),
        )
        Column {
            Text(book.title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            book.author?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            val series = book.series
            val libraryId = content.libraryId
            if (series != null && libraryId != null) {
                TextButton(
                    onClick = { onSeriesClick(libraryId, series) },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.keepsFocus(),
                ) {
                    Text(book.seriesLabel.orEmpty())
                }
            }
            Text(content.summary(), color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium)
            book.progressLabel?.let { Text(it, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium) }
            FlowRow(
                modifier = Modifier.padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // The one that was read last, or else the best one.
                val file = content.files.find { it.mediaLinkId == book.progress?.mediaLinkId } ?: content.files.firstOrNull()
                if (file != null) {
                    val canReadFile = canRead(file)
                    Button(
                        onClick = { onFileClick(file) },
                        colors = ButtonDefaults.buttonColors(contentColor = Color.White),
                        modifier = Modifier.focusHighlight(isFirst = true),
                    ) {
                        Icon(
                            if (canReadFile) Icons.AutoMirrored.Filled.MenuBook else Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        val isStarted = book.progress?.isFinished == false
                        Text(
                            text = if (!canReadFile) "Open in another app" else if (isStarted) "Continue" else "Read",
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
                val isFinished = book.progress?.isFinished == true
                OutlinedButton(
                    onClick = { onFinishedChange(!isFinished) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    modifier = Modifier.focusHighlight(),
                ) { Text(if (isFinished) "Mark as unread" else "Mark as read") }
            }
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
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(file.summary(), file.sizeBytes?.let(::formatBytes)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryTextColor,
            )
        }
        if (canRead) {
            IconButton(onClick = onOutsideClick, modifier = Modifier.padding(end = 8.dp).keepsFocus()) {
                if (file.format == BookFormat.COMIC) {
                    Icon(Icons.Default.Download, contentDescription = "Download ${file.name}")
                } else {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open ${file.name} in another app")
                }
            }
        }
    }
}
