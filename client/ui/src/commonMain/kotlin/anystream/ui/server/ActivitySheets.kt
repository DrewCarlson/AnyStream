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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.client.util.name
import anystream.client.util.place
import anystream.client.util.problemText
import anystream.client.util.title
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.presentation.server.ActivityEntryItems
import anystream.presentation.server.ActivityFailures
import anystream.presentation.server.ActivityItemGroup
import anystream.presentation.server.ActivityItemsModel
import anystream.presentation.server.AttentionGroup
import anystream.presentation.server.PauseLength
import anystream.presentation.server.canBePaused
import anystream.presentation.server.finishedAgo
import anystream.presentation.server.rememberNow
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.components.icon
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus

private const val SHOWN_FAILURES = 50
private const val SHOWN_ITEMS = 10
private const val MORE_ITEMS = 50
private val ITEM_HEIGHT = 52.dp

/** @param pauseAction null for those who can't pause anything. */
@Composable
internal fun TaskSheet(
    task: ActivityTask,
    status: String?,
    items: ActivityItemsModel?,
    pauseAction: MenuAction?,
    onCancel: () -> Unit,
    onTryNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isDone = task.state == ActivityState.DONE
    val actions = listOfNotNull(
        MenuAction("Try now", Icons.Rounded.Refresh, onClick = onTryNow).takeIf { task.canRetry && !isDone },
        MenuAction("Cancel task", Icons.Rounded.Close, onClick = onCancel).takeIf { task.canCancel && !isDone },
        pauseAction?.takeIf { task.kind.canBePaused && !isDone },
    )
    BottomSheet(onDismiss) {
        // Without an action nothing else could have the focus.
        Column(
            Modifier
                .fillMaxWidth()
                .takesFocus(actions.isEmpty())
                .scrollsWithKeys()
                .padding(bottom = Space.s),
        ) {
            SheetTitle(task.title, status)
            TaskProgress(task, Modifier.padding(horizontal = Space.l))
        }
        actions.forEachIndexed { index, action ->
            key(action.label) {
                MenuRow(
                    label = action.label,
                    icon = action.icon,
                    onClick = {
                        onDismiss()
                        action.onClick()
                    },
                    modifier = Modifier.takesFocus(index == 0),
                )
            }
        }
        if (items != null) Column { ActivityItemRows(items) }
    }
}

/** What some finished work was about. */
@Composable
internal fun EntrySheet(model: ActivityEntryItems) {
    BottomSheet(model.onDismiss) {
        // Without failed files nothing else could have the focus.
        val showFailures = model.onShowFailures
        Column(Modifier.fillMaxWidth().takesFocus(showFailures == null).scrollsWithKeys()) { SheetTitle(model.title, model.details) }
        if (showFailures != null) {
            MenuRow(
                label = "Show failed files",
                icon = Icons.Rounded.ErrorOutline,
                onClick = {
                    model.onDismiss()
                    showFailures()
                },
                modifier = Modifier.takesFocus(),
            )
        }
        Column { ActivityItemRows(model.items) }
    }
}

@Composable
private fun ColumnScope.ActivityItemRows(model: ActivityItemsModel) {
    val groups = model.groups
    when {
        groups == null && model.hasFailed -> RetryMessage("Couldn't load the details.", model.onRetry)
        groups == null -> LoadingRows(count = 2)
        groups.isEmpty() -> SettingsMessage(ActivityItemsModel.NONE, Modifier.padding(horizontal = Space.xs))
        else -> groups.forEach { group -> key(group.title) { ItemGroup(group) } }
    }
    if (model.isShortened) SettingsMessage(ActivityItemsModel.SHORTENED, Modifier.padding(horizontal = Space.xs))
}

@Composable
private fun ColumnScope.ItemGroup(group: ActivityItemGroup) {
    var shown by rememberSaveable { mutableIntStateOf(SHOWN_ITEMS) }
    Text(
        text = group.title,
        modifier = Modifier.padding(horizontal = Space.l).padding(top = Space.m, bottom = Space.xxs).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
    group.items.take(shown).forEach { ItemRow(it) }
    // Otherwise everything below would jump between two of them.
    repeat(group.rows - group.items.size) { Spacer(Modifier.height(ITEM_HEIGHT)) }
    if (group.items.size > shown) MenuRow("Show more", icon = null, onClick = { shown += MORE_ITEMS })
}

@Composable
private fun ItemRow(item: ActivityItem) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val now = rememberNow()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .scrollsWithKeys()
            .semantics(mergeDescendants = true) {}
            .heightIn(min = ITEM_HEIGHT)
            .padding(horizontal = Space.l, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = item.mediaKind?.icon ?: Icons.AutoMirrored.Rounded.InsertDriveFile,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = secondary,
        )
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.bodyMedium)
            val fileName = item.fileName.takeIf { item.state == ActivityItemState.FAILED }
            listOfNotNull(item.place, fileName).joinToString(" · ").ifEmpty { null }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = secondary)
            }
            item.problemText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        item.finishedAgo(now)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = secondary) }
    }
}

@Composable
internal fun PauseSheet(
    onPause: (PauseLength) -> Unit,
    onDismiss: () -> Unit,
) {
    BottomSheet(onDismiss) {
        SheetTitle("Pause background work", "Thumbnails, intros and credits, loudness, and optimized versions. Scans continue.")
        PauseLength.entries.forEachIndexed { index, length ->
            MenuRow(
                label = length.label,
                icon = null,
                onClick = {
                    onDismiss()
                    onPause(length)
                },
                modifier = Modifier.takesFocus(index == 0),
            )
        }
    }
}

@Composable
internal fun ReviewSheet(
    group: AttentionGroup,
    onDismiss: () -> Unit,
) {
    BottomSheet(onDismiss) {
        SheetTitle(group.name, group.matchedTitle?.let { "Matched with $it" })
        if (group.canKeepMatch) {
            MenuRow(
                label = "Keep this match",
                icon = Icons.Rounded.Check,
                onClick = {
                    onDismiss()
                    group.onKeepMatch()
                },
                modifier = Modifier.takesFocus(),
            )
        }
        group.chooseEpisodesLabel?.let { label ->
            MenuRow(
                label = label,
                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                onClick = {
                    onDismiss()
                    group.onChooseEpisodes()
                },
                modifier = if (group.canKeepMatch) Modifier else Modifier.takesFocus(),
            )
        }
        group.chooseOtherLabel?.let { label ->
            MenuRow(
                label = label,
                icon = Icons.Rounded.Search,
                onClick = {
                    onDismiss()
                    group.onChooseTitle()
                },
            )
        }
    }
}

@Composable
internal fun FailuresSheet(model: ActivityFailures) {
    val files = model.files
    BottomSheet(model.onDismiss) {
        SheetTitle(model.title, model.details)
        when {
            files == null && model.hasFailed -> {
                RetryMessage("Couldn't load the files.", model.onRetryLoading)
            }

            files == null -> {
                LoadingRows(count = 2)
            }

            files.isEmpty() -> {
                SettingsMessage("No failed files left", Modifier.takesFocus().scrollsWithKeys().padding(horizontal = Space.xs))
            }

            else -> {
                MenuRow("Try again", Icons.Rounded.Refresh, model.onTryAgain, Modifier.takesFocus())
                files.take(SHOWN_FAILURES).forEach { file -> key(file.mediaLinkId.value) { FailedFile(file) } }
                if (files.size > SHOWN_FAILURES) {
                    SettingsMessage("And ${files.size - SHOWN_FAILURES} more", Modifier.padding(horizontal = Space.xs))
                }
            }
        }
    }
}

@Composable
private fun FailedFile(file: ActivityFailure) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .scrollsWithKeys()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Space.l, vertical = Space.xs),
    ) {
        Text(file.fileName, style = MaterialTheme.typography.bodyMedium)
        listOfNotNull(file.message, file.libraryName).joinToString(" · ").ifEmpty { null }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
