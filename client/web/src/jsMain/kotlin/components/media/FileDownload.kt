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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import anystream.LocalAnyStreamClient
import anystream.components.ContextMenuItem
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.util.openDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Text

internal const val DOWNLOAD_FILE = "Download file"

/** Lets the browser download a file of the library as it is. Null for everybody but administrators. */
@Composable
internal fun rememberFileDownload(): ((MediaLinkId) -> Unit)? {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    if (!Permission.check(Permission.Global, permissions.orEmpty())) return null
    return { id ->
        scope.launch {
            try {
                openDownload(client.library.createDownloadUrl(id))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't download the file", ToastLevel.Error, "Check that it's still on the disk, and try again.")
            }
        }
    }
}

internal fun ((MediaLinkId) -> Unit).menuItem(id: MediaLinkId) = ContextMenuItem.action(DOWNLOAD_FILE, icon = "bi-download") { this(id) }

/** Between the other buttons of a file. */
@Composable
internal fun DownloadFileButton(
    id: MediaLinkId,
    onDownload: (MediaLinkId) -> Unit,
) = Button({
    classes("as-btn-secondary")
    type(ButtonType.Button)
    onClick { onDownload(id) }
}) {
    BiIcon("bi-download")
    Text(DOWNLOAD_FILE)
}
