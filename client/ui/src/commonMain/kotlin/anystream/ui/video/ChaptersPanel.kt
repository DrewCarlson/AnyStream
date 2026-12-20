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
package anystream.ui.video

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaMarker
import anystream.models.api.chapterName
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.util.formatted
import kotlin.time.Duration

internal const val CHAPTERS = "Chapters"

internal fun MediaMarker.name(chapters: List<MediaMarker>): String = chapterName(title, chapters.indexOf(this))

/**
 * Lets the user continue at one of the [chapters].
 *
 * @param pictureAt null when there are no pictures.
 * @param takesFocus for a keyboard or remote control, which start at the [current] one.
 */
@Composable
internal fun ChaptersPanel(
    chapters: List<MediaMarker>,
    current: MediaMarker?,
    pictureAt: ((Duration) -> ByteArray?)?,
    takesFocus: Boolean,
    onSelect: (MediaMarker) -> Unit,
    onClose: () -> Unit,
) {
    @Suppress("DEPRECATION")
    BackHandler(onBack = onClose)
    val first = chapters.indexOfFirst { it == current }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = first)
    val firstFocus = remember { FocusRequester() }
    // The row can come back while scrolling, and mustn't take the focus from another one then.
    var isFocusGiven by remember { mutableStateOf(!takesFocus) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)),
    ) {
        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { onClose() } })
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(Space.m)
                .widthIn(max = 480.dp)
                .clip(Corners.large)
                .background(colors.surfaceContainer)
                .pointerInput(Unit) { detectTapGestures {} }
                .padding(Space.s),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = PLAYER_BUTTON_SIZE),
            ) {
                if (!takesFocus) {
                    PlayerButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back to the options", onClick = onClose, iconSize = 24.dp)
                }
                Text(
                    text = CHAPTERS,
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = Space.s).semantics { heading() },
                )
            }
            LazyColumn(state = list, modifier = Modifier.selectableGroup()) {
                itemsIndexed(chapters) { index, chapter ->
                    if (index == first && !isFocusGiven) {
                        LaunchedEffect(Unit) {
                            firstFocus.requestFocus()
                            isFocusGiven = true
                        }
                    }
                    ChapterRow(
                        name = chapterName(chapter.title, index),
                        start = chapter.start,
                        isSelected = chapter == current,
                        pictureAt = pictureAt,
                        onClick = { onSelect(chapter) },
                        modifier = if (index == first) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
        }
    }
}

/** @param modifier is applied to what gets the focus. */
@Composable
private fun ChapterRow(
    name: String,
    start: Duration,
    isSelected: Boolean,
    pictureAt: ((Duration) -> ByteArray?)?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .focusBorder(Corners.small)
            .clip(Corners.small)
            .then(modifier)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.s, vertical = Space.xs),
    ) {
        Box(Modifier.size(20.dp)) {
            if (isSelected) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White)
        }
        if (pictureAt != null) {
            val picture by produceState<ImageBitmap?>(null, pictureAt, start) { value = pictureAt(start)?.let { decodePicture(it) } }
            Box(
                Modifier
                    .width(112.dp)
                    .aspectRatio(16f / 9f)
                    .clip(Corners.small)
                    .background(colors.surfaceContainerHighest),
            ) {
                picture?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
        Column {
            Text(
                text = name,
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(start.formatted(), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
        }
    }
}
