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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.cast.canCastFrom
import io.ktor.http.HttpStatusCode

/** What a folder of the server has inside. */
internal sealed interface FolderContent {
    class Known(
        /** With their whole path. */
        val folders: List<String>,
    ) : FolderContent

    /** It doesn't exist, or the server isn't allowed to open it. */
    data object Unreadable : FolderContent

    /** The user can only write a path. */
    data object Forbidden : FolderContent
}

/** What fields need besides their form. */
internal class FormServer(
    /** The address of this page on the web, for phones. Null when only this device could open it. */
    val link: String?,
    /** Gets null for the folders to start with. */
    val listFolders: suspend (path: String?) -> FolderContent,
)

/** Without one, folders are written and TVs have no code for phones. */
internal val LocalFormServer: ProvidableCompositionLocal<FormServer?> = compositionLocalOf { null }

/** @param path of the open page, like "settings/downloads". */
@Composable
internal fun rememberFormServer(
    client: AnyStreamClient,
    serverUrl: String?,
    path: String,
): FormServer =
    remember(client, serverUrl, path) {
        val link = serverUrl?.takeIf { it.isNotEmpty() && canCastFrom(it) }?.let { "${it.trimEnd('/')}/${path.trimStart('/')}" }
        FormServer(link) { folder ->
            try {
                client.library.listFiles(folder)?.let { FolderContent.Known(it.folders) } ?: FolderContent.Unreadable
            } catch (e: AnyStreamClientException) {
                if (e.response?.status == HttpStatusCode.Forbidden) FolderContent.Forbidden else FolderContent.Unreadable
            }
        }
    }
