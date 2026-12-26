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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import anystream.client.downloads.AudioDownloadItem
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.models.MetadataId
import anystream.presentation.downloads.DownloadsScreenModel
import anystream.presentation.downloads.canPlay
import anystream.presentation.downloads.canRetry
import anystream.presentation.downloads.detail
import anystream.presentation.downloads.downloadQualityOptions
import anystream.presentation.downloads.formatBytes
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.downloads.label
import anystream.presentation.downloads.shownProgress
import anystream.presentation.downloads.statusText
import anystream.ui.components.EmptyState
import anystream.ui.components.MediaImage
import anystream.ui.components.MessageBar
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.WatchedProgress
import anystream.ui.music.rowMotion
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.ToggleRow
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus
import kotlinx.coroutines.launch

/** What the user wants to delete. */
private class Removal(
    val label: String,
    val onConfirm: () -> Unit,
)

@Composable
internal fun DownloadsScreen(
    model: DownloadsScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayAudio: (AudioDownloadItem) -> Unit = {},
) {
    val items = model.items
    val count = items.orEmpty().size + model.audio.size
    var removed by remember { mutableStateOf<Removal?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Box(modifier.fillMaxSize()) {
        Column(Modifier.listWidth()) {
            ScreenHeader(
                title = "Downloads",
                onBackClick = onBackClick,
                subtitle = model.freeSpace.takeIf { it > 0 }?.let { "${formatBytes(it)} free on this device" },
            ) {
                if (count > 0) {
                    // They are below all downloads.
                    RoundIconButton(
                        icon = Icons.Rounded.Settings,
                        label = "Download settings",
                        onClick = { scope.launch { listState.animateScrollToItem(count) } },
                        isFilled = false,
                    )
                }
            }
            if (items == null) {
                LoadingList()
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().scrollsToEnds(listState),
                    contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
                ) {
                    if (count == 0) {
                        item(key = "empty") {
                            EmptyState("No downloads yet. Download videos and audio to play them offline.", Icons.Rounded.Download)
                        }
                    }
                    items(items, key = { it.mediaLinkId.value }, contentType = { "download" }) { item ->
                        DownloadRow(
                            item = item,
                            onPlay = { model.onPlay(item.mediaLinkId) },
                            onRetry = { model.onRetry(item) },
                            onRemove = { removed = Removal(item.record.title.label) { model.onRemove(item) } },
                            isFirst = item === items.first(),
                            modifier = Modifier.rowMotion(),
                        )
                    }
                    items(model.audio, key = { "${it.key.kind} ${it.key.id}" }, contentType = { "download" }) { item ->
                        AudioDownloadRow(
                            item = item,
                            onPlay = { onPlayAudio(item) },
                            onRetry = { model.onRetryAudio(item) },
                            onRemove = { removed = Removal(item.download.name) { model.onRemoveAudio(item) } },
                            isFirst = items.isEmpty() && item === model.audio.first(),
                            modifier = Modifier.rowMotion(),
                        )
                    }
                    item(key = "settings") { DownloadSettings(model) }
                    if (model.keptShows.isNotEmpty()) item(key = "shows") { KeptShows(model) }
                }
            }
        }
        MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
    }
    removed?.let { removal ->
        val focusManager = LocalFocusManager.current
        val keyFocus = LocalKeyFocus.current
        AlertDialog(
            onDismissRequest = { removed = null },
            modifier = Modifier.arrowKeys(),
            title = { Text("Delete download?") },
            text = { Text("${removal.label} will be deleted from this device but stays on the server.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        removed = null
                        // Its row would lose the focus.
                        if (keyFocus.isShown && !focusManager.moveFocus(FocusDirection.Down)) focusManager.moveFocus(FocusDirection.Up)
                        removal.onConfirm()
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
private fun DownloadSettings(model: DownloadsScreenModel) {
    SettingsGroup("New downloads") {
        ChoiceRow(
            label = "Quality",
            description = "Lower quality takes longer because the server transcodes it first",
            options = downloadQualityOptions,
            selected = model.quality,
            isEnabled = true,
            onSelect = model.onSetQuality,
        )
        ToggleRow(
            label = "Download over mobile data",
            description = "When off, downloads wait for Wi-Fi",
            isChecked = model.allowsMobileData,
            isEnabled = true,
            onCheckedChange = model.onSetAllowsMobileData,
        )
    }
}

@Composable
private fun KeptShows(model: DownloadsScreenModel) {
    SettingsGroup("Keep episodes", description = "New episodes replace the ones you've watched.") {
        model.keptShows.forEach { show ->
            key(show.id) {
                ChoiceRow(
                    label = show.name,
                    description = null,
                    options = keepEpisodesOptions(show.count),
                    selected = show.count,
                    isEnabled = true,
                    onSelect = { count -> model.onKeepEpisodes(show, count) },
                )
            }
        }
    }
}

@Composable
private fun DownloadRow(
    item: DownloadItem,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val title = item.record.title
    val isComplete = item.status == DownloadStatus.Complete
    val position = item.position
    DownloadRow(
        label = title.label,
        name = title.name,
        detail = title.episode?.label,
        status = item.statusText,
        progress = if (isComplete) position?.let { (it / item.record.info.runtime).toFloat() } else item.progress,
        imageId = title.episode?.showId ?: title.mediaId,
        isSquare = false,
        canPlay = isComplete,
        canRetry = item.canRetry,
        onPlay = onPlay,
        onRetry = onRetry,
        onRemove = onRemove,
        isFirst = isFirst,
        modifier = modifier,
    )
}

@Composable
private fun AudioDownloadRow(
    item: AudioDownloadItem,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) = DownloadRow(
    label = item.download.name,
    name = item.download.name,
    detail = item.detail,
    status = item.statusText,
    progress = item.shownProgress,
    imageId = item.download.coverId,
    isSquare = true,
    canPlay = item.canPlay,
    canRetry = item.canRetry,
    onPlay = onPlay,
    onRetry = onRetry,
    onRemove = onRemove,
    isFirst = isFirst,
    modifier = modifier,
)

/**
 * A press plays it, or downloads it again after a failure.
 *
 * @param label for the buttons, which are read without the rest.
 */
@Composable
private fun DownloadRow(
    label: String,
    name: String,
    detail: String?,
    status: String,
    progress: Float?,
    imageId: MetadataId?,
    isSquare: Boolean,
    canPlay: Boolean,
    canRetry: Boolean,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (canPlay || canRetry) {
                        Modifier
                            .keepsFocus(isFirst)
                            .focusShape(Corners.small)
                            .clickable(
                                onClickLabel = if (canPlay) "Play" else "Download again",
                                role = Role.Button,
                                onClick = if (canPlay) onPlay else onRetry,
                            )
                    } else {
                        Modifier.scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {}
                    },
                ).padding(Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val imageProvider = LocalImageProvider.current
            MediaImage(
                urls = remember(imageId) { listOfNotNull(imageId?.let { imageProvider.url("poster", it, 300) }) },
                title = "",
                modifier = Modifier.size(width = 48.dp, height = if (isSquare) 48.dp else 72.dp).clip(Corners.small),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                detail?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // The text tells it already.
                progress?.let { WatchedProgress(it, Modifier.clearAndSetSemantics {}) }
            }
            if (canRetry && !canPlay) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Then a press plays what is there already.
        if (canRetry && canPlay) {
            IconButton(onClick = onRetry) {
                Icon(
                    Icons.Rounded.Refresh,
                    contentDescription = "Download $label again",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onRemove) {
            Icon(
                Icons.Rounded.Delete,
                contentDescription = "Delete download of $label",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
