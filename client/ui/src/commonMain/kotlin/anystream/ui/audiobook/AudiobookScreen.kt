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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.AudiobookResponse
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.audiobook.ReloadAfterPlaying
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.audiobook.playedShare
import anystream.presentation.audiobook.progressLabel
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.audiobook.summary
import anystream.presentation.downloads.AudioDownloadModel
import anystream.ui.books.aboutAuthors
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SectionHeader
import anystream.ui.components.navigationBarHeight
import anystream.ui.downloads.AudioDownloadState
import anystream.ui.downloads.menuAction
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.music.CoverHeader
import anystream.ui.music.HeaderButton
import anystream.ui.music.HeaderLink
import anystream.ui.music.MusicDetails
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsWithKeys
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
) = Box(modifier) {
    ReloadAfterPlaying(isInPlayer, model.onPlayed)
    MusicDetails(model.state, "audiobook", onBackClick) { content ->
        LazyColumn(
            modifier = Modifier.contentWidth(),
            contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
        ) {
            item(key = "book") { BookHeader(content, isInPlayer, onPlay, model.onFinishedChange, onGroupClick, model.download) }
            content.overview?.ifBlank { null }?.let { overview ->
                item(key = "overview") {
                    Text(overview, Modifier.scrollsWithKeys().padding(horizontal = screenMargin, vertical = Space.xs))
                }
            }
            if (content.chapters.isNotEmpty()) {
                item(key = "chapters") { SectionHeader("Chapters") }
            }
            itemsIndexed(content.chapters) { index, chapter ->
                ChapterRow(
                    title = content.chapterTitle(index),
                    duration = chapter.duration,
                    isPlaying = index == playingChapter,
                    onClick = { onPlay(content, chapter.start) },
                    modifier = Modifier.playsWithKey { onPlay(content, chapter.start) },
                )
            }
            aboutAuthors(content.aboutAuthors, content.detailsUrl)
        }
    }
    MessageBar(
        message = model.message ?: model.download?.message,
        onDismiss = if (model.message == null) ({ model.download?.onMessageShown() ?: Unit }) else model.onMessageShown,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
    )
}

@Composable
private fun BookHeader(
    content: AudiobookResponse,
    isInPlayer: Boolean,
    onPlay: (book: AudiobookResponse, position: Duration?) -> Unit,
    onFinishedChange: (Boolean) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
    download: AudioDownloadModel?,
) {
    val book = content.book
    val canPlay = content.parts.isNotEmpty()
    CoverHeader(
        coverId = book.coverId,
        title = book.title,
        modifier = Modifier.playsWithKey({ onPlay(content, null) }.takeIf { canPlay }),
    ) { textAlign ->
        val alignment = if (textAlign == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s, alignment)) {
            book.authors.forEach { GroupLink(content, it, it, isSeries = false, onGroupClick) }
            book.series?.let { GroupLink(content, book.seriesLabel ?: it, it, isSeries = true, onGroupClick) }
        }
        if (book.narrators.isNotEmpty()) {
            Text("Read by ${book.narrators.joinToString()}", style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
        }
        val facts = listOfNotNull(content.summary().ifEmpty { null }, book.progressLabel).joinToString(" · ")
        Text(facts, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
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
            val restart = if (isInPlayer) null else finishedButton(content, onFinishedChange)
            OverflowMenu(listOf(MenuGroup(restart, download?.menuAction())))
        }
        AudioDownloadState(download)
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
