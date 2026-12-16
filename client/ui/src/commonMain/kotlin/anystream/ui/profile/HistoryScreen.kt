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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.semantics.contentDescription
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
import anystream.ui.components.MediaImage
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.settings.SettingsHeading
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus
import kotlin.time.Clock

@Composable
internal fun HistoryScreen(
    model: HistoryScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isClearing by rememberSaveable { mutableStateOf(false) }
    val entries = model.entries
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = "History", onBackClick = onBackClick, modifier = Modifier.listWidth()) {
            if (!entries.isNullOrEmpty()) {
                TextButton(onClick = model.onStatsClicked, modifier = Modifier.keepsFocus()) { Text("Statistics") }
                TextButton(
                    onClick = { isClearing = true },
                    modifier = Modifier.keepsFocus().semantics { contentDescription = "Clear history" },
                ) { Text("Clear") }
            }
        }
        if (model.hasFailedToDelete) Message("Your history couldn't be changed.", isError = true, modifier = Modifier.listWidth())
        when {
            entries == null && model.hasFailedToLoad -> StatusScreen(message = "Couldn't load your history.", onRetry = model.onRetry)
            entries == null -> StatusScreen()
            entries.isEmpty() && !model.hasMore -> StatusScreen(message = "What you watch for more than a minute appears here.")
            else -> EntryList(model, entries, onMediaClick)
        }
    }
    if (isClearing) {
        AlertDialog(
            onDismissRequest = { isClearing = false },
            modifier = Modifier.arrowKeys(),
            title = { Text("Clear history") },
            text = { Text("Everything is removed from your history. What you have watched stays marked, but this can't be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isClearing = false
                        model.onDeleteAll()
                    },
                ) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { isClearing = false }, modifier = Modifier.takesFocus()) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun EntryList(
    model: HistoryScreenModel,
    entries: List<HistoryEntry>,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val days = remember(entries) { entries.groupByDay(Clock.System.now()) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight()),
    ) {
        days.forEach { (day, dayEntries) ->
            item(key = day, contentType = "day") { SettingsHeading(day, Modifier.listWidth()) }
            items(dayEntries, key = { it.id }, contentType = { "entry" }) { entry ->
                EntryRow(
                    entry = entry,
                    onClick = entry.metadataId?.let { { onMediaClick(it) } },
                    onDelete = { model.onDelete(entry) },
                    isFirst = entry === entries.first(),
                )
            }
        }
        if (model.hasFailedToLoad) {
            item(key = "failed") {
                Column(Modifier.listWidth()) {
                    Message("Couldn't load your history.", isError = true)
                    TextButton(onClick = model.onRetry, modifier = Modifier.padding(horizontal = 4.dp).keepsFocus()) { Text("Retry") }
                }
            }
        } else if (model.hasMore) {
            item(key = "more") {
                LaunchedEffect(entries.size, model.isLoading) { if (!model.isLoading) model.onLoadMore() }
                Message("Loading…", modifier = Modifier.listWidth())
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
) {
    val focusManager = LocalFocusManager.current
    val keyFocus = LocalKeyFocus.current
    Row(
        modifier = Modifier.listWidth().padding(horizontal = 8.dp),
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
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
                    },
                ).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val imageProvider = LocalImageProvider.current
            val imageId = entry.showId ?: entry.metadataId
            MediaImage(
                urls = remember(imageId) { listOfNotNull(imageId?.let { imageProvider.url("poster", it, 300) }) },
                title = "",
                modifier = Modifier.size(width = 48.dp, height = 72.dp).clip(RoundedCornerShape(6.dp)),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                Icons.Default.Close,
                contentDescription = "Remove ${entry.label} from your history",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
