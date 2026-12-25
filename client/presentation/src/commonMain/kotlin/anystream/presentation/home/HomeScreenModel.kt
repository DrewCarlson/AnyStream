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
        /** What the top of the screen shows, null when nothing fits. It is also in its row. */
        val featured: MediaCardModel? = null,
        /** All rows in the order of the user, also hidden ones. Empty for older servers. */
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

data class HomeSection(
    val title: String,
    val cards: List<MediaCardModel>,
    /** Whether the cards continue something instead of opening its details. */
    val isWatching: Boolean = false,
    /** Contains more of the same. */
    val library: Library? = null,
    /** Shown instead of [cards]. */
    val albums: List<MusicAlbum> = emptyList(),
    /** Shown instead of [cards]. */
    val books: List<Book> = emptyList(),
    /** The [HomeRow.id], null for those that are always shown at the end. */
    val rowId: String? = null,
)

/** The row at [index] changes its place with the next one in the direction of [step]. */
fun List<HomeRow>.move(
    index: Int,
    step: Int,
): List<HomeRow> {
    val target = index + step
    if (index !in indices || target !in indices) return this
    return toMutableList().apply { add(target, removeAt(index)) }
}
