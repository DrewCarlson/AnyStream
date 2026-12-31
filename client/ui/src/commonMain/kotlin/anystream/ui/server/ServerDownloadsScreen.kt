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
package anystream.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import anystream.presentation.downloads.ServerDownloadItem
import anystream.presentation.downloads.ServerDownloadsScreenModel
import anystream.presentation.newepisodes.toBadge
import anystream.presentation.server.DownloadControl
import anystream.presentation.server.ServerDownloadGroup
import anystream.ui.components.DeleteDialog
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.PageActionButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.WatchedProgress
import anystream.ui.music.rowMotion
import anystream.ui.profile.LoadingList
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsHeading
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys

/** What the server downloads. Adding something and choosing files is only on web. */
@Composable
internal fun ServerDownloadsScreen(
    model: ServerDownloadsScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val downloads = model.downloads
    val isEmpty = downloads.isNullOrEmpty() && model.others.isEmpty()
    ServerPageBox(model.feedback, modifier) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(title = "Downloads", onBackClick = onBackClick, modifier = Modifier.listWidth()) {
                // Otherwise the page itself leads there.
                val hasSettings = !isEmpty || model.problems.isEmpty()
                model.onSettingsClicked?.takeIf { hasSettings }?.let { PageActionButton(Icons.Rounded.Settings, "Settings", it) }
            }
            // Requests also wait without a program that downloads.
            RequestsRow(model)
            when {
                downloads == null && model.hasFailed -> ErrorState("Couldn't load the downloads.", model.onRetry)

                downloads == null -> LoadingList()

                isEmpty && !model.hasFailed && model.problems.isNotEmpty() -> EmptyState(
                    message = model.problems.joinToString("\n"),
                    icon = Icons.Rounded.CloudDownload,
                    actionLabel = "Download settings",
                    onAction = model.onSettingsClicked,
                )

                else -> DownloadList(model, downloads)
            }
        }
    }
}

@Composable
private fun RequestsRow(model: ServerDownloadsScreenModel) {
    NavigationRow(
        label = "Requests",
        onClick = model.onRequestsClicked,
        modifier = Modifier.listWidth(),
        badge = model.waitingRequests.toBadge(),
    )
}

@Composable
private fun DownloadList(
    model: ServerDownloadsScreenModel,
    downloads: List<ServerDownloadItem>,
) {
    var removed by remember { mutableStateOf<ServerDownloadItem?>(null) }
    var showsOthers by rememberSaveable { mutableStateOf(false) }
    val state = rememberLazyListState()
    val groups = remember(downloads) { downloads.groupBy { it.group } }
    LazyColumn(
        state = state,
        modifier = Modifier
            .keepsFocusInside()
            .fillMaxSize()
            .fadesAtEnds(state)
            .scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        if (model.hasFailed) {
            item(key = "failed") { RetryMessage("Couldn't update the downloads.", model.onRetry, Modifier.listWidth()) }
        }
        items(model.problems, key = { "problem $it" }) { SettingsMessage(it, Modifier.listWidth(), isError = true) }
        if (downloads.isEmpty() && model.problems.isEmpty()) {
            item(key = "empty") { EmptyState("Nothing is downloading", Icons.Rounded.CloudDownload) }
        }
        ServerDownloadGroup.entries.forEach { group ->
            val items = groups[group] ?: return@forEach
            item(key = group.name, contentType = "group") { SettingsHeading(group.label, Modifier.listWidth().padding(top = Space.m)) }
            items(items, key = { it.id }, contentType = { "download" }) { download ->
                DownloadRow(
                    download = download,
                    onRemoveClick = { removed = download },
                    isFirst = download === downloads.first(),
                    modifier = Modifier.rowMotion(),
                )
            }
        }
        if (model.others.isNotEmpty()) {
            item(key = "others", contentType = "others") {
                ExpandableRow(
                    label = "Other downloads (${model.others.size})",
                    isExpanded = showsOthers,
                    onClick = { showsOthers = !showsOthers },
                    modifier = Modifier.listWidth().padding(top = Space.m),
                    isFirst = downloads.isEmpty(),
                )
            }
            if (showsOthers) {
                items(model.others, key = { it.id }, contentType = { "download" }) { download ->
                    DownloadRow(download, onRemoveClick = { removed = download }, isFirst = false, Modifier.rowMotion())
                }
            }
        }
    }
    removed?.let { download ->
        DeleteDialog(
            name = download.name,
            text = "What was downloaded already stays on the server.",
            onDelete = download.onRemove,
            onDismiss = { removed = null },
            verb = "Remove",
        )
    }
}

@Composable
private fun DownloadRow(
    download: ServerDownloadItem,
    onRemoveClick: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.listWidth().padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .scrollsWithKeys(isFirst)
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = Space.xs, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.xxs),
        ) {
            Text(download.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // The text tells it already.
            download.progress?.let { WatchedProgress(it, Modifier.clip(Corners.full).clearAndSetSemantics {}) }
            Text(
                text = download.detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            download.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
        val control = when (download.control) {
            DownloadControl.PAUSE -> MenuAction("Pause", Icons.Rounded.Pause, onClick = download.onControl)
            DownloadControl.RESUME -> MenuAction("Resume", Icons.Rounded.PlayArrow, onClick = download.onControl)
            null -> null
        }
        OverflowMenu(
            groups = listOf(MenuGroup(control, MenuAction("Remove", Icons.Rounded.Delete, isDestructive = true, onClick = onRemoveClick))),
            label = "More options for ${download.name}",
            title = download.name,
            isFilled = false,
        )
    }
}
