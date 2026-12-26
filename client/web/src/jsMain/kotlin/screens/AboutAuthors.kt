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
import anystream.components.media.PersonImage
import anystream.models.Person
import anystream.models.api.BookAuthor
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
