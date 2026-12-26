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
package anystream.presentation.library

import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaItem
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.presentation.core.ScreenModel
import anystream.presentation.home.HomePin
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel

sealed interface LibraryScreenModel : ScreenModel {
    data object Loading : LibraryScreenModel

    data class Loaded(
        val library: Library,
        val mediaItems: List<MediaItem>,
        val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
        /** The [mediaItems] as cards. */
        val cards: List<MediaCardModel> = emptyList(),
        /** Including those that aren't loaded yet. */
        val total: Int = mediaItems.size,
        /** Null when the server can't sort and filter. */
        val filters: LibraryFilters? = null,
        /** What the user chose. */
        val query: LibraryQuery = LibraryQuery(),
        /** What [mediaItems] are the result of, follows [query]. */
        val loadedQuery: LibraryQuery = query,
        val onQueryChange: (LibraryQuery) -> Unit = {},
        val paging: Paging = Paging.COMPLETE,
        val onLoadMore: () -> Unit = {},
        /** Where each letter starts, empty when there is no use for it. */
        val letters: Map<String, Int>? = emptyMap(),
        /** Loads everything up to the title at this place. */
        val onJumpTo: (offset: Int) -> Unit = {},
        /** Plays a title by chance that matches [query] and isn't watched, unless the query asks for it. */
        val onPlaySomething: () -> Unit = {},
        val isRefreshing: Boolean = false,
        val onRefresh: () -> Unit = {},
        val onChange: (MediaCardAction.Change) -> Unit = {},
        /** Keeps the [query] as a smart collection, null when the user can't or nothing is filtered. */
        val onSaveAsCollection: ((name: String) -> Unit)? = null,
        /** To show what was added last on the home screen, null when that isn't possible. */
        val homePin: HomePin? = null,
        /** Something that failed and was undone. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : LibraryScreenModel

    data object NotFound : LibraryScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : LibraryScreenModel
}

enum class Paging {
    COMPLETE,

    /** There are more to load. */
    READY,
    LOADING,
    FAILED,
}

val LibraryQuery.filterCount: Int
    get() = listOfNotNull(genre, decade, contentRating, watched, minRating, resolution, addedWithin, isStarted, isHdr, audioLanguage).size

fun LibraryQuery.withoutFilters(): LibraryQuery = LibraryQuery(sort, descending)

val LibraryQuery.isDescending: Boolean
    get() = descending ?: (sort != LibrarySort.TITLE && sort != LibrarySort.ARTIST)

val LibrarySort.label: String
    get() = when (this) {
        LibrarySort.TITLE -> "Title"
        LibrarySort.ADDED -> "Date added"
        LibrarySort.RELEASED -> "Release date"
        LibrarySort.RATING -> "Score"
        LibrarySort.MY_RATING -> "My rating"
        LibrarySort.LAST_WATCHED -> "Last watched"
        LibrarySort.EPISODE_ADDED -> "Newest episode"
        LibrarySort.RUNTIME -> "Length"
        LibrarySort.ARTIST -> "Artist"
    }

fun LibrarySort.directionLabel(isDescending: Boolean): String =
    when (this) {
        LibrarySort.TITLE, LibrarySort.ARTIST -> if (isDescending) "Z to A" else "A to Z"
        LibrarySort.ADDED, LibrarySort.RELEASED, LibrarySort.EPISODE_ADDED -> if (isDescending) "Newest first" else "Oldest first"
        LibrarySort.LAST_WATCHED -> if (isDescending) "Most recent first" else "Oldest first"
        LibrarySort.RATING, LibrarySort.MY_RATING -> if (isDescending) "Highest first" else "Lowest first"
        LibrarySort.RUNTIME -> if (isDescending) "Longest first" else "Shortest first"
    }

fun Library.sorts(filters: LibraryFilters = LibraryFilters()): List<LibrarySort> =
    LibrarySort.entries.filter { sort ->
        when (sort) {
            LibrarySort.RUNTIME -> mediaKind == MediaKind.MOVIE
            LibrarySort.MY_RATING -> filters.hasCollections
            LibrarySort.LAST_WATCHED -> filters.hasMoreFilters
            LibrarySort.EPISODE_ADDED -> filters.hasMoreFilters && mediaKind == MediaKind.TV
            LibrarySort.ARTIST -> false
            else -> true
        }
    }

/** For [LibraryQuery.addedWithin]. */
fun addedWithinLabel(days: Int): String =
    when (days) {
        7 -> "Last week"
        30 -> "Last month"
        90 -> "Last 3 months"
        365 -> "Last year"
        else -> "Last $days days"
    }

/** Like "1 movie" or "1,204 shows". */
fun Library.countLabel(count: Int): String {
    val kind = when (mediaKind) {
        MediaKind.MOVIE -> "movie"
        MediaKind.TV -> "show"
        MediaKind.MUSIC -> "album"
        MediaKind.AUDIOBOOK, MediaKind.BOOK -> "book"
        else -> "title"
    }
    return if (count == 1) "1 $kind" else "${formatCount(count)} ${kind}s"
}

/** Like "1,204". */
fun formatCount(count: Int): String =
    count
        .toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()
