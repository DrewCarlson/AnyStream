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
package anystream.ui.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.presentation.downloads.AudioDownloadModel
import anystream.ui.components.MenuAction
import anystream.ui.media.DownloadState

/** Null once it was started, [AudioDownloadState] is there then. */
internal fun AudioDownloadModel.menuAction(): MenuAction? =
    if (action.isStarted) null else MenuAction(action.label, Icons.Rounded.Download, onClick = action.onClick)

@Composable
internal fun AudioDownloadState(
    model: AudioDownloadModel?,
    modifier: Modifier = Modifier,
) {
    val action = model?.action?.takeIf { it.isStarted } ?: return
    Box(modifier) { DownloadState(action) }
}
