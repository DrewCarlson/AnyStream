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
package anystream.ui.saved

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.client.downloads.AudioDownloadItem
import anystream.models.MetadataId
import anystream.presentation.downloads.SavedItem
import anystream.presentation.downloads.SavedScreenModel
import anystream.presentation.downloads.SavedTitle
import anystream.presentation.downloads.canPlay
import anystream.ui.components.DeleteDialog
import anystream.ui.components.EmptyState
import anystream.ui.components.MediaImage
import anystream.ui.components.MessageBar
import anystream.ui.components.PageActionButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.WatchedProgress
import anystream.ui.music.rowMotion
import anystream.ui.profile.LoadingList
import anystream.ui.settings.SettingsHeading
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys

/** What the user has to confirm. */
private class Removal(
    val name: String,
    /** Whether the next episodes would be saved again. */
    val isKept: Boolean = false,
    val onConfirm: () -> Unit,
)

/** What a row does when it is pressed. */
private class Press(
    val label: String,
    val onClick: () -> Unit,
)

/**
 * What is on this device. Everything here works without the server, so a press plays a title instead of opening its page.
 *
 * @param onPlayAudio plays music and audiobooks.
 */
@Composable
internal fun SavedScreen(
    model: SavedScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayAudio: (AudioDownloadItem) -> Unit = {},
) {
    var removal by remember { mutableStateOf<Removal?>(null) }
    var openedShow by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val saving = model.saving
    val titles = model.titles
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(title = "Saved", onBackClick = onBackClick, modifier = Modifier.listWidth()) {
                PageActionButton(Icons.Rounded.Settings, "Settings", model.onSettingsClicked)
            }
            if (saving == null || titles == null) {
                LoadingList()
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.keepsFocusInside().fillMaxSize().scrollsToEnds(listState),
                    contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
                ) {
                    model.spaceText?.let { text -> item(key = "space") { UsedSpace(text, model.usedShare) } }
                    if (model.isEmpty) {
                        item(key = "empty") {
                            EmptyState(
                                "Nothing saved. Save movies and episodes to watch them without a connection.",
                                Icons.Rounded.Download,
                            )
                        }
                    }
                    if (saving.isNotEmpty()) {
                        item(key = "saving") { SettingsHeading("Being saved", Modifier.listWidth().padding(top = Space.m)) }
                        itemsIndexed(saving, key = { _, item -> "saving ${item.id}" }, contentType = { _, _ -> "item" }) { index, item ->
                            ItemRow(
                                item = item,
                                onPlayAudio = onPlayAudio,
                                removeIcon = Icons.Rounded.Close,
                                removeLabel = "Cancel saving ${item.label}",
                                onRemove = item.onRemove,
                                shape = rowShape(index == 0, index == saving.lastIndex),
                                isFirst = index == 0,
                                modifier = Modifier.rowMotion(),
                            )
                        }
                    }
                    if (titles.isNotEmpty()) {
                        item(key = "titles") { SettingsHeading("On this device", Modifier.listWidth().padding(top = Space.m)) }
                        titles.forEachIndexed { index, title ->
                            savedTitle(
                                title = title,
                                isOpen = openedShow == title.id,
                                onOpenChange = { openedShow = title.id.takeIf { _ -> it } },
                                onPlayAudio = onPlayAudio,
                                onAsk = { removal = it },
                                isTop = index == 0,
                                isBottom = index == titles.lastIndex,
                                isFirst = index == 0 && saving.isEmpty(),
                            )
                        }
                    }
                }
            }
        }
        MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))
    }
    val focusManager = LocalFocusManager.current
    val keyFocus = LocalKeyFocus.current
    removal?.let { chosen ->
        DeleteDialog(
            name = "${chosen.name} from this device",
            text = "It stays in the library." + if (chosen.isKept) " Its next episodes are no longer saved." else "",
            onDelete = {
                // Its row would lose the focus.
                if (keyFocus.isShown && !focusManager.moveFocus(FocusDirection.Down)) focusManager.moveFocus(FocusDirection.Up)
                chosen.onConfirm()
            },
            onDismiss = { removal = null },
            verb = "Remove",
        )
    }
}

/** The rows of a group are items of their own, as there can be hundreds. Together they look like one card. */
private fun rowShape(
    isTop: Boolean,
    isBottom: Boolean,
): Shape {
    val none = CornerSize(0.dp)
    return Corners.medium.run {
        copy(
            topStart = if (isTop) topStart else none,
            topEnd = if (isTop) topEnd else none,
            bottomStart = if (isBottom) bottomStart else none,
            bottomEnd = if (isBottom) bottomEnd else none,
        )
    }
}

/** A show with several episodes unfolds them, everything else is played. */
private fun LazyListScope.savedTitle(
    title: SavedTitle,
    isOpen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onPlayAudio: (AudioDownloadItem) -> Unit,
    onAsk: (Removal) -> Unit,
    isTop: Boolean,
    isBottom: Boolean,
    isFirst: Boolean,
) {
    val onRemove = { onAsk(Removal(title.name, title.isKept, title.onRemove)) }
    val only = title.items.singleOrNull()
    if (only != null) {
        item(key = title.id, contentType = "item") {
            ItemRow(
                item = only,
                onPlayAudio = onPlayAudio,
                removeIcon = Icons.Rounded.Delete,
                removeLabel = "Remove ${title.name}",
                onRemove = onRemove,
                shape = rowShape(isTop, isBottom),
                isFirst = isFirst,
                modifier = Modifier.rowMotion(),
            )
        }
        return
    }
    item(key = title.id, contentType = "show") {
        SavedRow(
            name = title.name,
            lines = listOf(title.detail),
            imageId = title.imageId,
            isSquare = title.isSquare,
            press = Press(if (isOpen) "Hide episodes" else "Show episodes") { onOpenChange(!isOpen) },
            shape = rowShape(isTop, isBottom && !isOpen),
            isFirst = isFirst,
            state = if (isOpen) "Expanded" else "Collapsed",
            icon = { Arrow(isOpen) },
            modifier = Modifier.rowMotion(),
        ) { RowButton(Icons.Rounded.Delete, "Remove ${title.name}", onRemove) }
    }
    if (!isOpen) return
    itemsIndexed(title.items, key = { _, item -> "${title.id} ${item.id}" }, contentType = { _, _ -> "episode" }) { index, item ->
        SavedRow(
            name = item.detail ?: item.name,
            lines = listOf(item.status),
            progress = item.progress,
            press = item.onPlay?.let { Press("Play", it) },
            shape = rowShape(isTop = false, isBottom = isBottom && index == title.items.lastIndex),
            isFirst = false,
            modifier = Modifier.rowMotion(),
        ) {
            item.onRetry?.let { RowButton(Icons.Rounded.Refresh, "Save ${item.label} again", it) }
            RowButton(Icons.Rounded.Delete, "Remove ${item.label}") { onAsk(Removal(item.label, onConfirm = item.onRemove)) }
        }
    }
}

@Composable
private fun UsedSpace(
    text: String,
    share: Float,
) {
    Column(
        modifier = Modifier.listWidth().padding(horizontal = Space.m, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        // The text tells it already.
        WatchedProgress(share, Modifier.clip(Corners.full).clearAndSetSemantics {})
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ItemRow(
    item: SavedItem,
    onPlayAudio: (AudioDownloadItem) -> Unit,
    removeIcon: ImageVector,
    removeLabel: String,
    onRemove: () -> Unit,
    shape: Shape,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val audio = item.audio?.takeIf { it.canPlay }
    val onPlay = item.onPlay ?: audio?.let { { onPlayAudio(it) } }
    val onRetry = item.onRetry
    SavedRow(
        name = item.name,
        lines = listOfNotNull(item.detail, item.status),
        progress = item.progress,
        imageId = item.imageId,
        isSquare = item.isSquare,
        hasFailed = item.hasFailed,
        press = when {
            onPlay != null -> Press("Play", onPlay)
            onRetry != null -> Press("Save again", onRetry)
            else -> null
        },
        shape = shape,
        isFirst = isFirst,
        icon = {
            if (onPlay == null && onRetry != null) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        modifier = modifier,
    ) {
        // Then a press plays what is there already.
        if (onPlay != null && onRetry != null) RowButton(Icons.Rounded.Refresh, "Save ${item.label} again", onRetry)
        RowButton(removeIcon, removeLabel, onRemove)
    }
}

/**
 * @param imageId of the picture, episodes below their show have none.
 * @param state whether it is unfolded, for screen readers.
 * @param icon tells what a press does.
 * @param buttons at the end, each is pressed on its own.
 */
@Composable
private fun SavedRow(
    name: String,
    lines: List<String>,
    press: Press?,
    shape: Shape,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    imageId: MetadataId? = null,
    isSquare: Boolean = false,
    hasFailed: Boolean = false,
    state: String? = null,
    icon: @Composable () -> Unit = {},
    buttons: @Composable () -> Unit,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .listWidth()
            .padding(horizontal = Space.m)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(end = Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (press == null) {
                        Modifier.scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {}
                    } else {
                        Modifier
                            .keepsFocus(isFirst)
                            .focusShape(Corners.small)
                            .clickable(onClickLabel = press.label, role = Role.Button, onClick = press.onClick)
                            .semantics { if (state != null) stateDescription = state }
                    },
                ).padding(horizontal = Space.s, vertical = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (imageId != null) {
                val imageProvider = LocalImageProvider.current
                MediaImage(
                    urls = remember(imageId) { listOf(imageProvider.url("poster", imageId, 300)) },
                    title = "",
                    modifier = Modifier.size(width = 48.dp, height = if (isSquare) 48.dp else 72.dp).clip(Corners.small),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                lines.forEachIndexed { index, line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (hasFailed && index == lines.lastIndex) MaterialTheme.colorScheme.error else secondary,
                    )
                }
                // The text tells it already.
                progress?.let { WatchedProgress(it, Modifier.fillMaxWidth().clearAndSetSemantics {}) }
            }
            icon()
        }
        buttons()
    }
}

@Composable
private fun Arrow(isOpen: Boolean) {
    val turn = animateFloatAsState(if (isOpen) 180f else 0f, if (prefersReducedMotion()) snap() else Motion.enter())
    Icon(
        imageVector = Icons.Rounded.KeyboardArrowDown,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.graphicsLayer { rotationZ = turn.value },
    )
}

@Composable
private fun RowButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}
