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
import anystream.components.CardImage
import anystream.components.ContextMenuState
import anystream.components.MediaShelf
import anystream.components.PosterCard
import anystream.components.cardMenu
import anystream.components.rememberContextMenuState
import anystream.models.MediaExtras
import anystream.models.MetadataId
import anystream.state.WatchStates

@Composable
internal fun MediaRelated(
    extras: MediaExtras,
    currentId: MetadataId,
    states: WatchStates,
) {
    val menu = rememberContextMenuState()
    val related = extras.related.run {
        movies.map { Triple(it.id, it.title, it.releaseYear) } + tvShows.map { Triple(it.id, it.name, it.releaseYear) }
    }
    // A collection with nothing but this movie isn't worth a row.
    extras.collection?.takeIf { it.movies.any { movie -> movie.id != currentId } }?.let { collection ->
        MediaShelf(collection.name, collection.movies, key = { it.id.value }) { movie ->
            TitleCard(movie.id, movie.title, movie.releaseYear, states, menu, isCurrent = movie.id == currentId)
        }
    }
    MediaShelf("More like this", related, key = { it.first.value }) { (id, title, year) -> TitleCard(id, title, year, states, menu) }
    menu.Render()
}

@Composable
internal fun TitleCard(
    id: MetadataId,
    title: String,
    subtitle: String?,
    states: WatchStates,
    menu: ContextMenuState,
    isCurrent: Boolean = false,
) {
    PosterCard(
        title = title,
        url = "/media/$id",
        images = listOf(CardImage(id)),
        menu = menu,
        subtitle = subtitle,
        state = states[id],
        isCurrent = isCurrent,
        menuItems = states.cardMenu(id, title),
    )
}
