/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.HistoryEntry
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.history.details
import anystream.presentation.history.groupByDay
import anystream.presentation.history.heading
import anystream.presentation.history.label
import anystream.presentation.server.rememberNow
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MediaImage
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.PageActionButton
import anystream.ui.components.ScreenHeader
import anystream.ui.forms.QuestionDialog
import anystream.ui.music.rowMotion
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsHeading
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

@Composable
internal fun HistoryScreen(
    model: HistoryScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var cleared by rememberSaveable { mutableStateOf<Cleared?>(null) }
    val entries = model.entries
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = "History", onBackClick = onBackClick, modifier = Modifier.listWidth()) {
            PageActionButton(Icons.Rounded.BarChart, "Statistics", model.onStatsClicked)
            val clear = MenuAction("Clear history", Icons.Rounded.DeleteSweep) { cleared = Cleared.WATCHED }
            val clearListens = MenuAction("Clear listening history", Icons.Rounded.MusicOff) { cleared = Cleared.LISTENED }
            OverflowMenu(
                groups = listOf(
                    MenuGroup(clear.takeIf { !entries.isNullOrEmpty() }, clearListens.takeIf { model.onClearListens != null }),
                ),
                isFilled = false,
            )
        }
        if (model.areListensCleared) SettingsMessage("Your listening history is cleared.", Modifier.listWidth())
        if (model.hasFailedToDelete) SettingsMessage("Couldn't update your history. Try again.", Modifier.listWidth(), isError = true)
        when {
            entries == null && model.hasFailedToLoad -> {
                ErrorState("Couldn't load your history.", model.onRetry)
            }

            entries == null -> {
                LoadingList()
            }

            entries.isEmpty() && !model.hasMore -> {
                EmptyState("No history yet. Videos appear after a minute of watching.", Icons.Rounded.History)
            }

            else -> {
                EntryList(model, entries, onMediaClick)
            }
        }
    }
    cleared?.let { kind ->
        ClearDialog(
            kind = kind,
            onClear = { if (kind == Cleared.WATCHED) model.onDeleteAll() else model.onClearListens?.invoke() },
            onDismiss = { cleared = null },
        )
    }
}

private enum class Cleared(
    val title: String,
    val text: String,
) {
    WATCHED("Clear history?", "This removes everything from your history and can't be undone. Titles stay marked as watched."),
    LISTENED("Clear listening history?", "This resets your recently played and most played music and can't be undone."),
}

@Composable
private fun ClearDialog(
    kind: Cleared,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    QuestionDialog(
        title = kind.title,
        text = kind.text,
        confirm = "Clear",
        onDismiss = onDismiss,
        onConfirm = {
            onDismiss()
            onClear()
        },
    )
}

@Composable
private fun EntryList(
    model: HistoryScreenModel,
    entries: List<HistoryEntry>,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val today = rememberNow().toLocalDateTime(TimeZoneContext.System.currentTimeZone()).date
    val days = remember(entries, today) { entries.groupByDay(Clock.System.now()) }
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().fadesAtEnds(state).scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        days.forEach { (day, dayEntries) ->
            item(key = day, contentType = "day") { SettingsHeading(day, Modifier.listWidth()) }
            items(dayEntries, key = { it.id }, contentType = { "entry" }) { entry ->
                EntryRow(
                    entry = entry,
                    onClick = entry.metadataId?.let { { onMediaClick(it) } },
                    onDelete = { model.onDelete(entry) },
                    isFirst = entry === entries.first(),
                    modifier = Modifier.rowMotion(),
                )
            }
        }
        if (model.hasFailedToLoad) {
            item(key = "failed") {
                RetryMessage("Couldn't load your history.", model.onRetry, Modifier.listWidth())
            }
        } else if (model.hasMore) {
            item(key = "more") {
                LaunchedEffect(entries.size, model.isLoading) { if (!model.isLoading) model.onLoadMore() }
                SettingsMessage("Loading…", modifier = Modifier.listWidth())
            }
        }
    }
}

@Composable
private fun EntryRow(
    entry: HistoryEntry,
    /** Null when the title is gone. */
    onClick: (() -> Unit)?,
    onDelete: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val keyFocus = LocalKeyFocus.current
    Row(
        modifier = modifier.listWidth().padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (onClick == null) {
                        Modifier.scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {}
                    } else {
                        Modifier
                            .keepsFocus(isFirst)
                            .focusShape(Corners.small)
                            .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
                    },
                ).padding(Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val imageProvider = LocalImageProvider.current
            val imageId = entry.showId ?: entry.metadataId
            MediaImage(
                urls = remember(imageId) { listOfNotNull(imageId?.let { imageProvider.url("poster", it, 300) }) },
                title = "",
                modifier = Modifier.size(width = 48.dp, height = 72.dp).clip(Corners.small),
            )
            Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(
                    text = entry.heading,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.details,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = {
                // The next entry gets the focus, which would start over at the top of the list without this one.
                if (keyFocus.isShown && !focusManager.moveFocus(FocusDirection.Down)) focusManager.moveFocus(FocusDirection.Up)
                onDelete()
            },
        ) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = "Remove ${entry.label} from your history",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
