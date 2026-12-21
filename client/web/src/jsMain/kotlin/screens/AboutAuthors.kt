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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import anystream.LocalAnyStreamClient
import anystream.client.util.CommandAction
import anystream.components.ContextMenuItem
import anystream.components.LocalToaster
import anystream.components.media.PersonImage
import anystream.components.submit
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.Person
import anystream.models.RefreshDepth
import anystream.models.api.BookAuthor
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*

/** What the internet tells about those who wrote a book. */
@Composable
internal fun AboutAuthors(
    authors: List<BookAuthor>,
    detailsUrl: String?,
) {
    val shown = authors.filter { it.biography.isNotEmpty() || it.hasPicture }
    if (shown.isNotEmpty()) {
        H2({ classes("as-media-section-title") }) { Text(if (shown.size == 1) "About the author" else "About the authors") }
        shown.forEach { author ->
            Div({ classes("as-book-author") }) {
                if (author.hasPicture) PersonImage(Person(author.id, author.name, tmdbId = null), imageType = "authors")
                Div {
                    H3 { Text(author.name) }
                    if (author.biography.isNotEmpty()) P({ classes("as-book-description") }) { Text(author.biography) }
                }
            }
        }
    }
    if (detailsUrl != null) {
        P({ classes("as-media-muted") }) {
            A(detailsUrl, {
                attr("target", "_blank")
                attr("rel", "noopener noreferrer")
            }) { Text("More on Open Library") }
        }
    }
}

/** Null for those who can't change the library. */
@Composable
internal fun refreshBookDetails(
    bookId: MetadataId,
    title: String,
): ContextMenuItem? {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val permissions by client.user.permissions.collectAsState(client.user.userPermissions())
    if (!Permission.check(Permission.ManageCollection, permissions.orEmpty())) return null
    return ContextMenuItem.action("Refresh details", icon = "bi-arrow-repeat") {
        scope.launch {
            toaster.submit(CommandAction.RefreshMetadata, title) { client.library.refreshMetadata(bookId, RefreshDepth.SELF_ONLY) }
        }
    }
}
