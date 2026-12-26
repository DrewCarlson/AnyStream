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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.MediaShelf
import anystream.components.OverflowMenu
import anystream.components.PosterImage
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.media.ArtworkDialog
import anystream.components.media.ArtworkFormat
import anystream.components.media.MediaBackButton
import anystream.components.media.changeArtwork
import anystream.components.rememberContextMenuState
import anystream.models.api.Book
import anystream.models.api.BookFile
import anystream.models.api.BookResponse
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.mediaState
import anystream.presentation.books.progressLabel
import anystream.presentation.books.seriesLabel
import anystream.presentation.books.summary
import anystream.util.seriesUrl
import kotlinx.browser.document
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLAnchorElement

@Composable
internal fun BookScreen(model: BookScreenModel) {
    val toaster = LocalToaster.current
    LaunchedEffect(model.message) {
        val message = model.message ?: return@LaunchedEffect
        toaster.show(message, ToastLevel.Error)
        model.onMessageShown()
    }
    MusicPage(model.state, "book") { BookPage(it, model) }
}

@Composable
private fun BookPage(
    content: BookResponse,
    model: BookScreenModel,
) {
    val book = content.book
    val menu = rememberContextMenuState()
    Section({ classes("as-media-hero") }) {
        MediaBackButton()
        Div({ classes("as-music-header") }) {
            Div({
                classes("as-book-cover")
                attr("aria-hidden", "true")
            }) { PosterImage(listOfNotNull(book.coverId?.let(::CardImage)), "", 600, icon = "bi-book") }
            Div {
                H1 { Text(book.title) }
                book.author?.let { P({ classes("as-music-artist") }) { Text(it) } }
                SeriesLink(content)
                P({ classes("as-media-muted") }) { Text(content.summary()) }
                ReadingProgressBar(book.mediaState?.progress, book.progressLabel)
                BookActions(content, model)
            }
        }
    }
    Div({ classes("as-person-titles") }) {
        if (content.description.isNotBlank()) P({ classes("as-media-overview", "as-book-description") }) { Text(content.description) }
        if (content.files.size > 1) {
            H2({ classes("as-media-section-title") }) { Text("Files") }
            Ul({ classes("as-music-tracks") }) { content.files.forEach { FileRow(book, it, model) } }
        }
        AboutAuthors(content.aboutAuthors, content.detailsUrl)
    }
    if (content.series.size > 1) {
        MediaShelf(book.series ?: "Series", content.series, key = { it.id.value }) { BookCard(it, menu, isCurrent = it.id == book.id) }
    }
    menu.Render()
}

@Composable
private fun SeriesLink(content: BookResponse) {
    val name = content.book.series ?: return
    val libraryId = content.libraryId ?: return
    P {
        CardLink(seriesUrl(libraryId, name), { classes("as-media-muted") }) { Text(content.book.seriesLabel ?: name) }
    }
}

@Composable
private fun BookActions(
    content: BookResponse,
    model: BookScreenModel,
) {
    val file = content.files.firstOrNull() ?: return
    val progress = content.book.progress
    val isFinished = progress?.isFinished == true
    var isChangingArtwork by remember { mutableStateOf(false) }
    if (isChangingArtwork) ArtworkDialog(content.book.id, onClose = { isChangingArtwork = false }, format = ArtworkFormat.COVER)
    Div({ classes("as-music-actions") }) {
        CardLink("/read/${content.book.id}", { classes("as-btn-primary") }) {
            BiIcon("bi-book")
            Text(
                if (progress == null) {
                    "Read"
                } else if (isFinished) {
                    "Read again"
                } else {
                    "Continue"
                },
            )
        }
        FinishedButton(isFinished, "Mark as read", "Mark as unread", model.onFinishedChange)
        if (content.files.size == 1) {
            IconButton("bi-download", "Download") { model.onOpenFile(file.mediaLinkId, ::download) }
        }
        val forget = if (progress != null && !isFinished) resetProgress("Mark as unread") { model.onFinishedChange(false) } else null
        val managing = listOfNotNull(changeArtwork { isChangingArtwork = true }, refreshBookDetails(content.book.id, content.book.title))
        OverflowMenu(listOf(listOfNotNull(forget), managing))
    }
}

@Composable
internal fun FinishedButton(
    isFinished: Boolean,
    finishLabel: String,
    resetLabel: String,
    onChange: (Boolean) -> Unit,
) {
    IconButton(
        icon = if (isFinished) "bi-check-circle-fill" else "bi-check-circle",
        label = if (isFinished) resetLabel else finishLabel,
        isActive = isFinished,
    ) { onChange(!isFinished) }
}

internal fun resetProgress(
    label: String,
    onClick: () -> Unit,
) = ContextMenuItem.action(label, icon = "bi-arrow-counterclockwise", onClick = onClick)

/** How far the user has come in a book, [label] also tells when it is finished. */
@Composable
internal fun ReadingProgressBar(
    share: Float?,
    label: String?,
) {
    if (label == null) return
    Div({ classes("as-book-progress") }) {
        if (share != null) {
            Progress({
                attr("max", "1")
                attr("value", share.toString())
                attr("aria-hidden", "true")
            })
        }
        Span { Text(label) }
    }
}

@Composable
private fun FileRow(
    book: Book,
    file: BookFile,
    model: BookScreenModel,
) {
    Li({ classes("as-book-file") }) {
        Span({ classes("as-music-names") }) {
            Span({ classes("as-music-title") }) { Text(file.name) }
            Span({ classes("as-music-muted") }) { Text(file.summary()) }
        }
        CardLink("/read/${book.id}/${file.mediaLinkId}", {
            classes("as-btn-secondary")
            attr("aria-label", "Read ${file.name}")
        }) { Text("Read") }
        IconButton("bi-download", "Download ${file.name}") { model.onOpenFile(file.mediaLinkId, ::download) }
    }
}

/** Browsers would show a PDF instead of saving it. */
private fun download(url: String) {
    val link = document.createElement("a") as HTMLAnchorElement
    link.href = url
    link.download = ""
    link.click()
}
