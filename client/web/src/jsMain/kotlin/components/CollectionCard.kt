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
package anystream.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import anystream.components.activity.BiIcon
import anystream.models.MediaCollection
import anystream.models.MetadataId
import anystream.presentation.collection.sizeLabel
import anystream.routing.Routes
import org.jetbrains.compose.web.dom.Article
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

private const val POSTER_COUNT = 3

@Composable
internal fun CollectionCard(collection: MediaCollection) {
    val url = "/${Routes.Collection(collection.id).path}"
    Article({ classes("as-poster-card", "as-poster-wide") }) {
        Div({ classes("as-poster") }) {
            CardLink(url, {
                classes("as-poster-link")
                attr("aria-label", "${collection.name}, ${collection.sizeLabel}")
            }) { CollectionPosters(collection.posterIds) }
        }
        // The artwork is the link for the keyboard, a second stop with the same target is only in the way.
        Div({ classes("as-poster-caption") }) {
            CardLink(url, {
                classes("as-poster-title")
                attr("title", collection.name)
                attr("tabindex", "-1")
            }) { Text(collection.name) }
            Div({ classes("as-poster-subtitle") }) { Text(collection.sizeLabel) }
        }
    }
}

/** The posters of the first titles next to each other. */
@Composable
internal fun CollectionPosters(posterIds: List<MetadataId>) {
    Div({
        classes("as-collection-posters")
        attr("aria-hidden", "true")
    }) {
        posterIds.take(POSTER_COUNT).forEach { id ->
            key(id) { Div { PosterImage(listOf(CardImage(id)), "", 300) } }
        }
        if (posterIds.isEmpty()) BiIcon("bi-collection-play")
    }
}
