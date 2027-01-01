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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.facts
import anystream.presentation.books.progressLabel
import anystream.presentation.books.seriesLabel
import anystream.presentation.books.summary
import anystream.presentation.downloads.formatBytes
import anystream.presentation.manage.ManagedTitle
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SectionHeader
import anystream.ui.components.icon
import anystream.ui.manage.TitleOptionSheets
import anystream.ui.manage.TitleOptionsMenu
import anystream.ui.manage.TitleRatings
import anystream.ui.manage.message
import anystream.ui.media.ExpandableText
import anystream.ui.media.LibraryLink
import anystream.ui.media.LinkChips
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.SectionRow
import anystream.ui.music.CoverHeader
import anystream.ui.music.CoverPage
import anystream.ui.music.HeaderButton
import anystream.ui.music.HeaderLink
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.screenMargin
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
    onAuthorClick: (name: String) -> Unit = {},
    onAudiobookClick: (MetadataId) -> Unit = {},
    showsEpub: Boolean = epubContent() != null,
    hasOtherReaders: Boolean = hasOtherReaders(),
) {
    val uriHandler = LocalUriHandler.current
    val canRead = { file: BookFile -> file.hasPages || file.format == BookFormat.COMIC || (file.format == BookFormat.EPUB && showsEpub) }
    var message by remember { mutableStateOf<String?>(null) }
    Box(modifier) {
        CoverPage(
            state = model.state,
            name = "book",
            title = { it.book.title },
            onBackClick = onBackClick,
            coverRatio = POSTER_ASPECT_RATIO,
        ) { content ->
            val onOutsideClick = if (hasOtherReaders) {
                { file: BookFile -> model.onOpenFile(file.mediaLinkId, uriHandler::openUri) }
            } else {
                null
            }
            // Null when nothing here can show the file.
            val fileClick = { file: BookFile ->
                if (canRead(file)) {
                    { onReadClick(content.book.id, file.mediaLinkId) }
                } else {
                    onOutsideClick?.let { open -> { open(file) } }
                }
            }
            item(key = "book") {
                BookHeader(content, canRead, fileClick, onOutsideClick, onSeriesClick, onAuthorClick, model, onMessage = { message = it })
            }
            relatedBooks(
                otherEdition = content.audiobookId?.let { LibraryLink("Audiobook", MediaKind.AUDIOBOOK.icon) { onAudiobookClick(it) } },
                next = content.nextInSeries?.takeIf { content.book.progress?.isFinished == true }?.let { next ->
                    LibraryLink("Next in series: ${next.title}", Icons.Rounded.SkipNext) { onBookClick(next.id) }
                },
            )
            if (content.description.isNotEmpty()) {
                item(key = "description") {
                    ExpandableText(
                        text = content.description,
                        modifier = Modifier.padding(horizontal = screenMargin, vertical = Space.xs),
                        isAlwaysReachable = true,
                    )
                }
            }
            // The buttons are for the only one.
            if (content.files.size > 1) {
                item(key = "files") { SectionHeader("Files") }
                items(content.files, key = { it.mediaLinkId.value }, contentType = { "file" }) { file ->
                    FileRow(file, canRead(file), fileClick(file), onOutsideClick?.let { open -> { open(file) } })
                }
            }
            if (content.series.size > 1) {
                item(key = "series") {
                    SectionRow("More in ${content.book.series.orEmpty()}", content.series, key = { it.id.value }) { book ->
                        BookCard(
                            book = book,
                            onClick = onBookClick,
                            width = windowSize.posterWidth,
                            subtitle = book.number?.let { "Number $it" },
                        )
                    }
                }
            }
            if (content.moreByAuthor.isNotEmpty()) {
                item(key = "more by author") {
                    SectionRow("More by ${content.book.authors.firstOrNull().orEmpty()}", content.moreByAuthor, key = { it.id.value }) {
                        BookCard(book = it, onClick = onBookClick, width = windowSize.posterWidth, subtitle = it.seriesLabel)
                    }
                }
            }
            bookFacts(content.facts())
            aboutAuthors(content.aboutAuthors, content.detailsUrl)
        }
        TitleOptionSheets(model.options)
        when {
            model.message != null -> BookMessage(model.message, model.onMessageShown)
            message != null -> BookMessage(message, onDismiss = { message = null })
            else -> BookMessage(model.options.message, model.options.onFeedbackShown)
        }
    }
}

@Composable
private fun BookHeader(
    content: BookResponse,
    canRead: (BookFile) -> Boolean,
    fileClick: (BookFile) -> (() -> Unit)?,
    onOutsideClick: ((BookFile) -> Unit)?,
    onSeriesClick: (LibraryId, name: String) -> Unit,
    onAuthorClick: (name: String) -> Unit,
    model: BookScreenModel,
    onMessage: (String) -> Unit,
) {
    val book = content.book
    CoverHeader(book.coverId, book.title, coverRatio = POSTER_ASPECT_RATIO) { textAlign ->
        if (model.options.rating == null) {
            // Older servers have no page for them.
            book.author?.let { Text(it, style = MaterialTheme.typography.titleLarge, textAlign = textAlign) }
        } else {
            book.authors.forEach { HeaderLink(it, onClick = { onAuthorClick(it) }) }
        }
        val series = book.series
        val libraryId = content.libraryId
        if (series != null && libraryId != null) {
            HeaderLink(book.seriesLabel.orEmpty(), onClick = { onSeriesClick(libraryId, series) })
        }
        val onlyFile = content.files.singleOrNull()
        val facts = listOfNotNull(
            content.summary().ifEmpty { null },
            onlyFile?.sizeBytes?.let(::formatBytes),
            book.progressLabel,
        ).joinToString(" · ")
        Text(facts, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
        TitleRatings(book.title, model.options, if (textAlign == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start)
        // The one that was read last, or else the best one. Another one only when nothing here can show it.
        val preferred = content.files.find { it.mediaLinkId == book.progress?.mediaLinkId } ?: content.files.firstOrNull()
        val file = preferred?.takeIf { fileClick(it) != null } ?: content.files.firstOrNull { fileClick(it) != null } ?: preferred
        val onFileClick = file?.let(fileClick)
        if (file != null && onFileClick == null) Text(unreadableMessage(file), textAlign = textAlign)
        Row(
            modifier = Modifier.padding(top = Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (file != null && onFileClick != null) {
                val canReadFile = canRead(file)
                // A position belongs to its file.
                val isStarted = book.progress?.let { !it.isFinished && (it.mediaLinkId ?: file.mediaLinkId) == file.mediaLinkId } == true
                HeaderButton(
                    label = if (!canReadFile) {
                        "Open in another app"
                    } else if (isStarted) {
                        "Continue"
                    } else {
                        "Read"
                    },
                    icon = if (canReadFile) Icons.AutoMirrored.Rounded.MenuBook else Icons.AutoMirrored.Rounded.OpenInNew,
                    onClick = onFileClick,
                )
            }
            val isFinished = book.progress?.isFinished == true
            RoundIconButton(
                icon = if (isFinished) Icons.Rounded.CheckCircle else Icons.Outlined.CheckCircle,
                label = if (isFinished) "Mark as unread" else "Mark as read",
                onClick = { model.onFinishedChange(!isFinished) },
                isFilled = false,
                isFirst = onFileClick == null,
            )
            val forget = if (book.progress == null || isFinished) {
                null
            } else {
                MenuAction("Mark as unread", Icons.Rounded.RestartAlt) { model.onFinishedChange(false) }
            }
            // Opening another file already gives it to an app.
            val openFile = onlyFile?.takeIf { onOutsideClick != null && canRead(it) }?.let {
                val isComic = it.format == BookFormat.COMIC
                MenuAction(
                    label = if (isComic) "Download file" else "Open in another app",
                    icon = if (isComic) Icons.Rounded.Download else Icons.AutoMirrored.Rounded.OpenInNew,
                    onClick = { onOutsideClick?.invoke(it) },
                )
            }
            val managed = ManagedTitle(book.id, MediaType.BOOK, book.title, book.authors.joinToString())
            TitleOptionsMenu(managed, model.options, MenuGroup(forget, openFile), onMessage)
        }
    }
}

/** Only TVs have nothing else that could show it. */
internal fun unreadableMessage(file: BookFile) = "This TV can't show ${file.label} books."

/** The same work in another form, and what comes after a finished book. */
internal fun LazyListScope.relatedBooks(
    otherEdition: LibraryLink?,
    next: LibraryLink?,
) {
    val links = listOfNotNull(next, otherEdition)
    if (links.isNotEmpty()) item(key = "related") { LinkChips(links) }
}

@Composable
private fun FileRow(
    file: BookFile,
    canRead: Boolean,
    onClick: (() -> Unit)?,
    onOutsideClick: (() -> Unit)?,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .keepsFocus()
                .focusShape(Corners.small)
                .then(
                    if (onClick == null) {
                        // It can still be read what it is.
                        Modifier.focusable()
                    } else {
                        Modifier.clickable(
                            onClickLabel = if (canRead) "Read" else "Open in another app",
                            role = Role.Button,
                            onClick = onClick,
                        )
                    },
                ).heightIn(min = 48.dp)
                .padding(horizontal = screenMargin, vertical = Space.xs),
        ) {
            Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(file.summary(), file.sizeBytes?.let(::formatBytes)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryTextColor,
            )
            if (onClick == null) Text(unreadableMessage(file), style = MaterialTheme.typography.bodySmall, color = SecondaryTextColor)
        }
        // Opening another file already gives it to an app.
        if (canRead && onOutsideClick != null) {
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
