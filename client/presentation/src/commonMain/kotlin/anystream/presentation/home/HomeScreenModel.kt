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
package anystream.presentation.home

import androidx.compose.runtime.Immutable
import anystream.models.Library
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.Book
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeRow
import anystream.models.api.MusicAlbum
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.WatchlistItem
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel

sealed interface HomeScreenModel : ScreenModel {
    data object Loading : HomeScreenModel

    data class Loaded(
        val libraries: List<Library>,
        val recentlyAdded: RecentlyAdded,
        val popular: Popular,
        val watchlist: List<WatchlistItem> = emptyList(),
        val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
        /** What can be continued and all of the above except [libraries] as rows of cards. */
        val sections: List<HomeSection> = emptyList(),
        /** What the top of the screen shows, null when nothing fits. It is also in its row, which the apps for touch leave out. */
        val featured: MediaCardModel? = null,
        /** All rows as the server has them, also hidden ones. See [withDefaults]. Empty for older servers. */
        val rows: List<HomeRow> = emptyList(),
        val discovery: List<DiscoveryRow> = emptyList(),
        val isRefreshing: Boolean = false,
        val onRefresh: () -> Unit = {},
        val onChange: (MediaCardAction.Change) -> Unit = {},
        /** Something that failed and was undone, or that was removed. */
        val message: String? = null,
        /** Takes back what [message] tells, null when that isn't possible. */
        val onUndo: (() -> Unit)? = null,
        val onMessageShown: () -> Unit = {},
    ) : HomeScreenModel

    data object Empty : HomeScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
        /** Null when there are none to watch instead. */
        val onDownloadsClicked: (() -> Unit)? = null,
    ) : HomeScreenModel
}

@Immutable
data class HomeSection(
    val title: String,
    val cards: List<MediaCardModel> = emptyList(),
    /** Whether the cards continue something instead of opening its details. */
    val isWatching: Boolean = false,
    /** Contains more of the same. */
    val library: Library? = null,
    val albums: List<MusicAlbum> = emptyList(),
    val books: List<Book> = emptyList(),
    /** The [HomeRowChoice.id]. */
    val rowId: String? = null,
) {
    /** All of the above in the order they are shown. */
    val items: List<HomeItem> = weave(cards, albums, books)
}

@Immutable
sealed interface HomeItem {
    val id: MetadataId

    data class Title(
        val card: MediaCardModel,
    ) : HomeItem {
        override val id: MetadataId get() = card.metadataId
    }

    data class Album(
        val album: MusicAlbum,
    ) : HomeItem {
        override val id: MetadataId get() = album.id
    }

    data class Read(
        val book: Book,
    ) : HomeItem {
        override val id: MetadataId get() = book.id
    }
}

/** The first ones of each kind come early. Servers don't tell when albums and books were added, only their order. */
private fun weave(
    cards: List<MediaCardModel>,
    albums: List<MusicAlbum>,
    books: List<Book>,
): List<HomeItem> =
    buildList {
        val nextCards = cards.iterator()
        val nextAlbums = albums.iterator()
        val nextBooks = books.iterator()
        while (nextCards.hasNext() || nextAlbums.hasNext() || nextBooks.hasNext()) {
            repeat(2) { if (nextCards.hasNext()) add(HomeItem.Title(nextCards.next())) }
            if (nextAlbums.hasNext()) add(HomeItem.Album(nextAlbums.next()))
            if (nextBooks.hasNext()) add(HomeItem.Read(nextBooks.next()))
        }
    }

/** The row at [index] changes its place with the next one in the direction of [step]. */
fun <T> List<T>.move(
    index: Int,
    step: Int,
): List<T> {
    val target = index + step
    if (index !in indices || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(index)) }
}
