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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import anystream.ui.components.MediaImage
import anystream.ui.components.MessageBar
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.music.MusicDetails
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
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
            contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight()),
        ) {
            item(key = "book") { BookHeader(content, isInPlayer, onPlay, model.onFinishedChange, onGroupClick) }
            content.overview?.ifBlank { null }?.let { overview ->
                item(key = "overview") { Text(overview, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            }
            if (content.chapters.isNotEmpty()) {
                item(key = "chapters") {
                    Text(
                        text = "Chapters",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                    )
                }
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
        }
    }
    MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
}

@Composable
private fun BookHeader(
    content: AudiobookResponse,
    isInPlayer: Boolean,
    onPlay: (book: AudiobookResponse, position: Duration?) -> Unit,
    onFinishedChange: (Boolean) -> Unit,
    onGroupClick: (AudiobookGroupKey) -> Unit,
) {
    val book = content.book
    val images = LocalImageProvider.current
    FlowRow(
        modifier = Modifier
            .playsWithKey({ onPlay(content, null) }.takeIf { content.parts.isNotEmpty() })
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        MediaImage(
            urls = remember(book.coverId) { listOfNotNull(book.coverId?.let { images.url("poster", it, 600) }) },
            title = "",
            modifier = Modifier.size(180.dp).clip(RoundedCornerShape(6.dp)),
        )
        Column {
            Text(
                text = book.title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                book.authors.forEach { GroupButton(content, it, it, isSeries = false, onGroupClick) }
                book.series?.let { GroupButton(content, book.seriesLabel ?: it, it, isSeries = true, onGroupClick) }
            }
            if (book.narrators.isNotEmpty()) {
                Text("Read by ${book.narrators.joinToString()}", style = MaterialTheme.typography.bodyMedium)
            }
            Text(content.summary(), color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium)
            book.progressLabel?.let { Text(it, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium) }
            FlowRow(
                modifier = Modifier.padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onPlay(content, null) },
                    enabled = content.parts.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(contentColor = Color.White),
                    modifier = Modifier.focusHighlight(isFirst = true),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(if (book.playedShare == null) "Play" else "Continue", Modifier.padding(start = 8.dp))
                }
                // The player would store its own position again.
                if (!isInPlayer) FinishedButtons(content, onFinishedChange)
            }
        }
    }
}

@Composable
private fun FlowRowScope.FinishedButtons(
    content: AudiobookResponse,
    onFinishedChange: (Boolean) -> Unit,
) {
    val progress = content.book.progress
    if (progress?.isFinished != true) {
        OutlinedButton(
            onClick = { onFinishedChange(true) },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            modifier = Modifier.focusHighlight(),
        ) { Text("Mark as finished") }
    }
    if (progress != null) {
        OutlinedButton(
            onClick = { onFinishedChange(false) },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            modifier = Modifier.focusHighlight(),
        ) { Text("Mark as not started") }
    }
}

@Composable
private fun GroupButton(
    content: AudiobookResponse,
    label: String,
    name: String,
    isSeries: Boolean,
    onGroupClick: (AudiobookGroupKey) -> Unit,
) {
    val libraryId = content.libraryId
    TextButton(
        onClick = { libraryId?.let { onGroupClick(AudiobookGroupKey(it, name, isSeries)) } },
        enabled = libraryId != null,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.keepsFocus(),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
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
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = if (isPlaying) MaterialTheme.colorScheme.primary else Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (duration > Duration.ZERO) Text(duration.formatted(), color = SecondaryTextColor)
    }
}
