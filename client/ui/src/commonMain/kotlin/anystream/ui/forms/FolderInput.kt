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
package anystream.ui.forms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingControl
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.theme.Space

/** The folder around this one, null for the list to start with. */
internal fun parentFolder(path: String): String? {
    val separator = if ('/' in path) '/' else '\\'
    val parent = path.trimEnd('/', '\\').substringBeforeLast(separator, missingDelimiterValue = "")
    return when {
        parent.isNotEmpty() -> if (parent.endsWith(':')) parent + separator else parent

        // The only one above /media.
        separator == '/' && path.trimEnd('/').length > 1 -> "/"

        else -> null
    }.takeIf { it != path }
}

internal fun folderName(path: String): String =
    path
        .trimEnd('/', '\\')
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .ifEmpty { path }

/** Goes through the folders of the server. The open one is the answer. */
@Composable
internal fun FolderInput(
    path: String,
    onChange: (String) -> Unit,
    control: SettingControl.Folder,
    name: String,
    end: FieldEnd,
    modifier: Modifier = Modifier,
    error: String? = null,
) {
    val server = LocalFormServer.current
    var retries by remember { mutableIntStateOf(0) }
    // With the path that it belongs to, as the next one takes a moment.
    var shown by remember { mutableStateOf<Pair<String, FolderContent>?>(null) }
    val focus = LocalFormFrame.current?.focus
    val row = LocalFormRow.current
    LaunchedEffect(server, path, retries) {
        if (server == null || shown?.second == FolderContent.Forbidden) return@LaunchedEffect
        shown = path to server.listFolders(path.ifEmpty { null })
        withFrameNanos {}
        if (row != null) focus?.request(row.id)
    }
    if (server == null || shown?.second == FolderContent.Forbidden) {
        TextInput(
            value = path,
            onValueChange = onChange,
            name = name,
            end = end,
            keyboard = FieldKind.PATH.keyboard(end.action),
            error = error,
            example = "/media",
            isMono = true,
            modifier = modifier,
        )
        return
    }
    val content = shown?.takeIf { it.first == path }?.second
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (path.isNotEmpty()) {
            Text(
                text = path,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            FolderRow("One folder up", Icons.Rounded.ArrowUpward, isFirst = false) { onChange(parentFolder(path).orEmpty()) }
        }
        when (content) {
            null -> {
                Skeleton {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        repeat(3) { SkeletonBox(Modifier.fillMaxWidth().height(optionHeight), OptionCorners) }
                    }
                }
            }

            is FolderContent.Known -> {
                content.folders.forEachIndexed { index, folder ->
                    key(folder) { FolderRow(folderName(folder), Icons.Rounded.Folder, isFirst = index == 0) { onChange(folder) } }
                }
                if (content.folders.isEmpty()) FieldHelp("No folders in here")
            }

            else -> {
                FormProblem("The server can't read this folder.") {
                    FormButton("Try again", { retries += 1 }, Modifier.takesFormFocus())
                }
            }
        }
        if (control.none != null && path.isNotEmpty()) FormButton(control.none.orEmpty(), { onChange("") }, Modifier.takesFormFocus())
    }
}

@Composable
private fun FolderRow(
    title: String,
    icon: ImageVector,
    isFirst: Boolean,
    onClick: () -> Unit,
) = PressSurface(
    pressModifier = Modifier.clickable(role = Role.Button, onClick = onClick),
    modifier = Modifier.takesFormFocus(isFirst),
    shape = OptionCorners,
    color = OptionColor,
) { RowContent(title, icon = icon) }
