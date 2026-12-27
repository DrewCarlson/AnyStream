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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import anystream.client.util.title
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.presentation.server.ActivityFailures
import anystream.presentation.server.AttentionGroup
import anystream.presentation.server.PauseLength
import anystream.presentation.server.canBePaused
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus

private const val SHOWN_FAILURES = 50

/** @param pauseAction null for those who can't pause anything. */
@Composable
internal fun TaskSheet(
    task: ActivityTask,
    status: String?,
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
            CurrentFiles(task.current)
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
    }
}

private class MostLines {
    var count = 0
}

/** Keeps its height when there are fewer for a moment, or the actions below would jump. */
@Composable
private fun CurrentFiles(files: List<String>) {
    val lines = remember { MostLines() }
    lines.count = maxOf(lines.count, files.size)
    if (lines.count == 0) return
    Column(
        modifier = Modifier.padding(horizontal = Space.l).padding(top = Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Text("Now", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        repeat(lines.count) { index ->
            Text(
                text = files.getOrNull(index).orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
        MenuRow(
            label = "Keep this match",
            icon = Icons.Rounded.Check,
            onClick = {
                onDismiss()
                group.onKeepMatch()
            },
            modifier = Modifier.takesFocus(),
        )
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
