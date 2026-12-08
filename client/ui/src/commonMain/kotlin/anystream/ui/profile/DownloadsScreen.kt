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
package anystream.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.presentation.downloads.DownloadsScreenModel
import anystream.presentation.downloads.canRetry
import anystream.presentation.downloads.downloadQualityOptions
import anystream.presentation.downloads.formatBytes
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.downloads.label
import anystream.presentation.downloads.statusText
import anystream.ui.components.MediaImage
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.WatchedProgress
import anystream.ui.components.navigationBarHeight
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.ToggleRow
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus

@Composable
internal fun DownloadsScreen(
    model: DownloadsScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = model.items
    var removed by remember { mutableStateOf<DownloadItem?>(null) }
    Box(modifier.fillMaxSize()) {
        Column(Modifier.listWidth()) {
            ScreenHeader(title = "Downloads", onBackClick = onBackClick)
            if (items == null) {
                StatusScreen()
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight()),
                ) {
                    item(key = "network") {
                        ToggleRow(
                            label = "Download over mobile data",
                            description = "Otherwise downloads wait for Wi-Fi.",
                            isChecked = model.allowsMobileData,
                            isEnabled = true,
                            onCheckedChange = model.onSetAllowsMobileData,
                        )
                    }
                    item(key = "quality") {
                        ChoiceRow(
                            label = "Quality",
                            description = "Smaller files are converted by the server first.",
                            options = downloadQualityOptions,
                            selected = model.quality,
                            isEnabled = true,
                            onSelect = model.onSetQuality,
                        )
                    }
                    items(model.keptShows, key = { "show ${it.id.value}" }) { show ->
                        ChoiceRow(
                            label = show.name,
                            description = "Always on this device, until you have watched them.",
                            options = keepEpisodesOptions(show.count),
                            selected = show.count,
                            isEnabled = true,
                            onSelect = { count -> model.onKeepEpisodes(show, count) },
                        )
                    }
                    item(key = "space") { Message("${formatBytes(model.freeSpace)} free on this device") }
                    if (items.isEmpty()) {
                        item(key = "empty") { Message("Movies and episodes that you download can be watched here without a connection.") }
                    }
                    items(items, key = { it.mediaLinkId.value }) { item ->
                        DownloadRow(
                            item = item,
                            onPlay = { model.onPlay(item.mediaLinkId) },
                            onRetry = { model.onRetry(item) },
                            onRemove = { removed = item },
                            isFirst = item === items.first(),
                        )
                    }
                }
            }
        }
        MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter))
    }
    removed?.let { item ->
        val focusManager = LocalFocusManager.current
        val keyFocus = LocalKeyFocus.current
        AlertDialog(
            onDismissRequest = { removed = null },
            modifier = Modifier.arrowKeys(),
            title = { Text("Delete download") },
            text = { Text("${item.record.title.label} is deleted from this device. It stays on the server.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        removed = null
                        // Its row would lose the focus.
                        if (keyFocus.isShown && !focusManager.moveFocus(FocusDirection.Down)) focusManager.moveFocus(FocusDirection.Up)
                        model.onRemove(item)
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { removed = null }, modifier = Modifier.takesFocus()) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun DownloadRow(
    item: DownloadItem,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    isFirst: Boolean,
) {
    val title = item.record.title
    val isComplete = item.status == DownloadStatus.Complete
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (isComplete) {
                        Modifier
                            .keepsFocus(isFirst)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = "Play", role = Role.Button, onClick = onPlay)
                    } else {
                        Modifier.scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {}
                    },
                ).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val imageProvider = LocalImageProvider.current
            val imageId = title.episode?.showId ?: title.mediaId
            MediaImage(
                urls = remember(imageId) { listOf(imageProvider.url("poster", imageId, 300)) },
                title = "",
                modifier = Modifier.size(width = 48.dp, height = 72.dp).clip(RoundedCornerShape(6.dp)),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                title.episode?.let {
                    Text(
                        text = it.label,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = item.statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val position = item.position
                // The text tells it already.
                val progress = if (isComplete) position?.let { (it / item.record.info.runtime).toFloat() } else item.progress
                progress?.let { WatchedProgress(it, Modifier.clearAndSetSemantics {}) }
            }
        }
        if (item.canRetry) {
            IconButton(onClick = onRetry) {
                Icon(Icons.Default.Refresh, contentDescription = "Download ${title.label} again")
            }
        }
        IconButton(onClick = onRemove) {
            Icon(
                Icons.Default.Delete,
                contentDescription = "Delete download of ${title.label}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
