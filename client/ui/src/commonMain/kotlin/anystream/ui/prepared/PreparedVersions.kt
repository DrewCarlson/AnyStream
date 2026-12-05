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
package anystream.ui.prepared

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.presentation.prepared.PreparedVersionModel
import anystream.presentation.prepared.PreparedVersionsModel
import anystream.ui.components.BottomSheet
import anystream.ui.media.SecondaryTextColor
import anystream.ui.util.arrowKeys
import anystream.ui.util.takesFocus

/** Shows what is converted in advance for a title, and orders more. */
@Composable
internal fun PreparedVersions(model: PreparedVersionsModel) {
    var deleted by remember { mutableStateOf<PreparedVersionModel?>(null) }
    deleted?.let { version ->
        DeleteDialog(version, onConfirm = { model.onDelete(version) }, onDismiss = { deleted = null })
        return
    }
    BottomSheet(model.onDismiss) {
        Text(
            text = "Prepare versions",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp).semantics { heading() },
        )
        Line("The server converts the video now, and plays it later without converting it again.", isSecondary = true)
        model.message?.let { Line(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        val versions = model.versions
        val failure = model.failure
        when {
            failure != null -> {
                Line(failure)
                Choice("Close", model.onDismiss, Modifier.takesFocus())
            }

            versions == null -> {
                CircularProgressIndicator(Modifier.padding(16.dp).align(Alignment.CenterHorizontally))
            }

            else -> {
                model.qualities.forEachIndexed { index, quality ->
                    Choice(quality.label, { model.onOrder(quality) }, Modifier.takesFocus(index == 0))
                }
                Versions(model, versions, onDelete = { if (it.isQueued) model.onDelete(it) else deleted = it })
            }
        }
    }
}

@Composable
private fun Versions(
    model: PreparedVersionsModel,
    versions: List<PreparedVersionModel>,
    onDelete: (PreparedVersionModel) -> Unit,
) {
    if (versions.isEmpty()) return
    Text(
        text = "Ordered",
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(horizontal = 16.dp).padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
    model.waitingFor?.let { Line(it, isSecondary = true) }
    versions.forEach { version ->
        key(version.id) { VersionRow(version, onRetry = { model.onRetry(version) }, onDelete = { onDelete(version) }) }
    }
    if (model.moreCount > 0) Line("And ${model.moreCount} more", isSecondary = true)
}

@Composable
private fun VersionRow(
    version: PreparedVersionModel,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(version.name, style = MaterialTheme.typography.titleMedium)
            Text("${version.quality} · ${version.state}", style = MaterialTheme.typography.bodyMedium, color = SecondaryTextColor)
            version.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
        if (version.canRetry) VersionButton("Try again", version, onRetry)
        VersionButton(if (version.isQueued) "Cancel" else "Delete", version, onDelete)
    }
}

@Composable
private fun VersionButton(
    text: String,
    version: PreparedVersionModel,
    onClick: () -> Unit,
) {
    TextButton(onClick, Modifier.semantics { contentDescription = "$text: ${version.name}, ${version.quality}" }) { Text(text) }
}

@Composable
private fun Choice(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Line(
    text: String,
    modifier: Modifier = Modifier,
    isSecondary: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isSecondary) SecondaryTextColor else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun DeleteDialog(
    version: PreparedVersionModel,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text("Delete this version?") },
        text = { Text("${version.name}, ${version.quality}. The original stays, but it is converted again when somebody needs it.") },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
            ) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.takesFocus()) { Text("Cancel") } },
    )
}
