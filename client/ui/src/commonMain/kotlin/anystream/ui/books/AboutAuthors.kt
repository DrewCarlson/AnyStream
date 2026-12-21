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
package anystream.ui.books

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.Person
import anystream.models.api.BookAuthor
import anystream.ui.components.PersonImage
import anystream.ui.components.SectionHeader
import anystream.ui.media.SecondaryTextColor
import anystream.ui.theme.Space
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsWithKeys

/** What the internet tells about those who wrote a book. */
internal fun LazyListScope.aboutAuthors(
    authors: List<BookAuthor>,
    detailsUrl: String?,
) {
    val shown = authors.filter { it.biography.isNotEmpty() || it.hasPicture }
    if (shown.isNotEmpty()) {
        item(key = "authors") { SectionHeader(if (shown.size == 1) "About the author" else "About the authors") }
        items(shown, key = { "author ${it.id.value}" }) { author ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .scrollsWithKeys()
                    .padding(horizontal = screenMargin, vertical = Space.xs),
                horizontalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                if (author.hasPicture) PersonImage(Person(author.id, author.name, tmdbId = null), size = 72.dp, imageType = "authors")
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(author.name, style = MaterialTheme.typography.titleMedium)
                    if (author.biography.isNotEmpty()) Text(author.biography)
                }
            }
        }
    }
    if (detailsUrl != null) {
        item(key = "details source") {
            Text(
                text = "Some details are from Open Library.",
                modifier = Modifier.padding(horizontal = screenMargin, vertical = Space.xs),
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
