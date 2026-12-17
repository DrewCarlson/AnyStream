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

private const val POSTER_COUNT = 4

/** A list of titles, like a playlist, with the posters of the first ones as its cover. */
@Composable
internal fun CoverCard(
    title: String,
    url: String,
    subtitle: String,
    posterIds: List<MetadataId>,
    icon: String,
) {
    Article({ classes("as-poster-card", "as-poster-square") }) {
        Div({ classes("as-poster") }) {
            CardLink(url, {
                classes("as-poster-link")
                attr("aria-label", "$title, $subtitle")
            }) { PosterCover(posterIds, icon) }
        }
        // The artwork is the link for the keyboard, a second stop with the same target is only in the way.
        Div({ classes("as-poster-caption") }) {
            CardLink(url, {
                classes("as-poster-title")
                attr("title", title)
                attr("tabindex", "-1")
            }) { Text(title) }
            Div({ classes("as-poster-subtitle") }) { Text(subtitle) }
        }
    }
}

@Composable
internal fun CollectionCard(collection: MediaCollection) {
    CoverCard(
        title = collection.name,
        url = "/${Routes.Collection(collection.id).path}",
        subtitle = collection.sizeLabel,
        posterIds = collection.posterIds,
        icon = COLLECTION_ICON,
    )
}

internal const val COLLECTION_ICON = "bi-collection-play"

/** Up to four posters that fill the square around them, or [icon] when there are none. */
@Composable
internal fun PosterCover(
    posterIds: List<MetadataId>,
    icon: String,
) {
    val shown = posterIds.take(POSTER_COUNT)
    Div({
        classes("as-cover")
        attr("data-count", shown.size.toString())
        attr("aria-hidden", "true")
    }) {
        shown.forEach { id ->
            key(id) { Div { PosterImage(listOf(CardImage(id)), "", 300) } }
        }
        if (shown.isEmpty()) BiIcon(icon)
    }
}
