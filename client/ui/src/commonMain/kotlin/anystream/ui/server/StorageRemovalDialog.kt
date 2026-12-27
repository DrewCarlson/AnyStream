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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.presentation.server.StorageRemoval
import anystream.ui.forms.FieldHelp
import anystream.ui.forms.FormFrame
import anystream.ui.forms.SwitchRow
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus

private const val FILES_ON_TV = 5

/** All rows are made at once. */
private const val MOST_FILES = 100

/** Shows exactly which files are removed. */
@Composable
internal fun StorageRemovalDialog(removal: StorageRemoval) {
    val files = removal.files
    var deleteFiles by remember(files) { mutableStateOf(false) }
    FormFrame(
        title = if (files.size == 1) "Remove 1 video?" else "Remove ${files.size} videos?",
        mainText = if (deleteFiles) "Delete files" else "Remove",
        onMain = { removal.onRemove(deleteFiles) },
        onClose = removal.onDismiss,
        hasChanges = false,
        isBusy = false,
        isLow = true,
    ) {
        Text(
            text = "${removal.size}. Watch progress is lost unless you have another version.",
            style = MaterialTheme.typography.bodyLarge,
        )
        if (removal.canDeleteFiles) {
            SwitchRow("Also delete the files from disk", deleteFiles, { deleteFiles = it }, Modifier.padding(top = Space.m))
        }
        Text(
            text = if (deleteFiles) {
                "This permanently deletes the videos and their subtitles. You can't undo this."
            } else {
                "The files stay on your disk and come back with the next scan."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (deleteFiles) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.s).semantics { liveRegion = LiveRegionMode.Polite },
        )
        // The buttons are below, a remote control would have to pass every file first.
        val shown = files.take(if (LocalKeyFocus.current.isTelevision) FILES_ON_TV else MOST_FILES)
        shown.forEach { file ->
            key(file.id.value) {
                Text(
                    text = file.path,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().scrollsWithKeys().padding(vertical = Space.xxs),
                )
            }
        }
        if (shown.size < files.size) FieldHelp("And ${files.size - shown.size} more")
    }
}
