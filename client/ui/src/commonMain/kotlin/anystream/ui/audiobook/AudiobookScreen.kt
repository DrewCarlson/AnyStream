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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.audiobook.ReloadAfterPlaying
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.audiobook.facts
import anystream.presentation.audiobook.playedShare
import anystream.presentation.audiobook.progressLabel
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.audiobook.summary
import anystream.presentation.manage.ManagedTitle
import anystream.ui.books.BookMessage
import anystream.ui.books.aboutAuthors
import anystream.ui.books.bookFacts
import anystream.ui.books.relatedBooks
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SectionHeader
import anystream.ui.components.icon
import anystream.ui.manage.TitleOptionSheets
import anystream.ui.manage.TitleOptionsMenu
import anystream.ui.manage.TitleRatings
import anystream.ui.manage.message
import anystream.ui.media.ExpandableText
import anystream.ui.media.LibraryLink
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.SectionRow
import anystream.ui.music.CoverHeader
import anystream.ui.music.CoverPage
import anystream.ui.music.HeaderButton
import anystream.ui.music.HeaderDownload
import anystream.ui.music.HeaderDownloadState
import anystream.ui.music.HeaderLink
import anystream.ui.music.headerMenuAction
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize
import anystream.util.formatted
import kotlin.time.Duration

/**
 * @param isInPlayer whether the player has this book, also while it is paused.
 * @param playingChapter the index of the chapter that is highlighted.
 * @param onPlay null as the position continues where the user was.
 */
@Composable
internal fun AudiobookScreen(
    model: AudiobookScreenModel,
    isInPlayer: Boolean,
    playingChapter: Int?,
    onPlay: (book: AudiobookResponse, position: Duration?) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onAuthorClick: (name: String) -> Unit = {},
    onBookClick: (MetadataId) -> Unit = {},
    onEbookClick: (MetadataId) -> Unit = {},
) = Box(modifier) {
    var message by remember { mutableStateOf<String?>(null) }
    ReloadAfterPlaying(isInPlayer, model.onPlayed)
    CoverPage(model.state, "audiobook", title = { it.book.title }, onBackClick) { content ->
        item(key = "book") { BookHeader(content, isInPlayer, onPlay, onGroupClick, onAuthorClick, model, onMessage = { message = it }) }
        relatedBooks(
            otherEdition = content.ebookId?.let { LibraryLink("Ebook", MediaKind.BOOK.icon) { onEbookClick(it) } },
            next = content.nextInSeries?.takeIf { content.book.progress?.isFinished == true }?.let { next ->
                LibraryLink("Next in series: ${next.title}", Icons.Rounded.SkipNext) { onBookClick(next.id) }
            },
        )
        content.overview?.ifBlank { null }?.let { overview ->
            item(key = "overview") {
                ExpandableText(overview, Modifier.padding(horizontal = screenMargin, vertical = Space.xs), isAlwaysReachable = true)
            }
        }
        if (content.chapters.isNotEmpty()) {
            item(key = "chapters") { SectionHeader("Chapters") }
        }
        itemsIndexed(content.chapters, contentType = { _, _ -> "chapter" }) { index, chapter ->
            ChapterRow(
                title = content.chapterTitle(index),
                duration = chapter.duration,
                isPlaying = index == playingChapter,
                onClick = { onPlay(content, chapter.start) },
                modifier = Modifier.playsWithKey { onPlay(content, chapter.start) },
            )
        }
        if (content.series.size > 1) {
            item(key = "series") {
                SectionRow("More in ${content.book.series.orEmpty()}", content.series, key = { it.id.value }) { book ->
                    AudiobookCard(book, onBookClick, width = windowSize.posterWidth, subtitle = book.seriesPart?.let { "Part $it" })
                }
            }
        }
        if (content.moreByAuthor.isNotEmpty()) {
            item(key = "more by author") {
                SectionRow("More by ${content.book.authors.firstOrNull().orEmpty()}", content.moreByAuthor, key = { it.id.value }) {
                    AudiobookCard(it, onBookClick, width = windowSize.posterWidth, subtitle = it.seriesLabel)
                }
            }
        }
        bookFacts(content.facts())
        aboutAuthors(content.aboutAuthors, content.detailsUrl)
    }
    TitleOptionSheets(model.options)
    val download = model.download
    when {
        model.message != null -> BookMessage(model.message, model.onMessageShown)
        download?.message != null -> BookMessage(download.message, download.onMessageShown)
        message != null -> BookMessage(message, onDismiss = { message = null })
        else -> BookMessage(model.options.message, model.options.onFeedbackShown)
    }
}

@Composable
private fun BookHeader(
    content: AudiobookResponse,
    isInPlayer: Boolean,
    onPlay: (book: AudiobookResponse, position: Duration?) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
    onAuthorClick: (name: String) -> Unit,
    model: AudiobookScreenModel,
    onMessage: (String) -> Unit,
) {
    val download = model.download
    val book = content.book
    val canPlay = content.parts.isNotEmpty()
    CoverHeader(
        coverId = book.coverId,
        title = book.title,
        modifier = Modifier.playsWithKey({ onPlay(content, null) }.takeIf { canPlay }),
    ) { textAlign ->
        val alignment = if (textAlign == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s, alignment)) {
            book.authors.forEach { name ->
                // Older servers have no page for them.
                if (model.options.rating == null) {
                    GroupLink(content, name, name, isSeries = false, onGroupClick)
                } else {
                    HeaderLink(name, onClick = { onAuthorClick(name) })
                }
            }
            book.series?.let { GroupLink(content, book.seriesLabel ?: it, it, isSeries = true, onGroupClick) }
        }
        if (book.narrators.isNotEmpty()) {
            Text("Read by ${book.narrators.joinToString()}", style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
        }
        val facts = listOfNotNull(content.summary().ifEmpty { null }, book.progressLabel).joinToString(" · ")
        Text(facts, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
        TitleRatings(book.title, model.options, alignment)
        Row(
            modifier = Modifier.padding(top = Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderButton(
                label = if (book.playedShare == null) "Play" else "Continue",
                icon = Icons.Rounded.PlayArrow,
                onClick = { onPlay(content, null) },
                isEnabled = canPlay,
            )
            // The player would store its own position again.
            val restart = if (isInPlayer) null else finishedButton(content, model.onFinishedChange)
            HeaderDownload(download)
            val managed = ManagedTitle(book.id, MediaType.AUDIOBOOK, book.title, book.authors.joinToString())
            TitleOptionsMenu(managed, model.options, MenuGroup(restart, download.headerMenuAction()), onMessage)
        }
        HeaderDownloadState(download)
    }
}

/** @return what else can be done about the position, null for nothing. */
@Composable
private fun finishedButton(
    content: AudiobookResponse,
    onFinishedChange: (Boolean) -> Unit,
): MenuAction? {
    val progress = content.book.progress
    val isFinished = progress?.isFinished == true
    RoundIconButton(
        icon = if (isFinished) Icons.Rounded.CheckCircle else Icons.Outlined.CheckCircle,
        label = if (isFinished) "Mark as not started" else "Mark as finished",
        onClick = { onFinishedChange(!isFinished) },
        isFilled = false,
    )
    if (progress == null || isFinished) return null
    return MenuAction("Mark as not started", Icons.Rounded.RestartAlt) { onFinishedChange(false) }
}

@Composable
private fun GroupLink(
    content: AudiobookResponse,
    label: String,
    name: String,
    isSeries: Boolean,
    onGroupClick: (AudiobookGroupKey) -> Unit,
) {
    val libraryId = content.libraryId
    HeaderLink(
        text = label,
        onClick = { libraryId?.let { onGroupClick(AudiobookGroupKey(it, name, isSeries)) } },
        isEnabled = libraryId != null,
    )
}

/** Also in the player. */
@Composable
internal fun ChapterRow(
    title: String,
    duration: Duration,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(onClickLabel = "Play", role = Role.Button, onClick = onClick)
            .semantics { selected = isPlaying }
            .heightIn(min = 48.dp)
            .padding(start = screenMargin, top = Space.xs, end = screenEndMargin, bottom = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (duration > Duration.ZERO) Text(duration.formatted(), color = SecondaryTextColor, style = MaterialTheme.typography.bodySmall)
    }
}
