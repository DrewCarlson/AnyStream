/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.models.api

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** What the home screen consists of, in the usual order. The ids are stored and sent, so they must not change. */
enum class HomeRowType(
    val id: String,
    val title: String,
) {
    CONTINUE_WATCHING("continue-watching", "Continue watching"),
    WATCHLIST("watchlist", "Watchlist"),
    CONTINUE_LISTENING("continue-listening", "Continue listening"),
    RECENTLY_ADDED_MOVIES("recently-added-movies", "Recently added movies"),
    RECENTLY_ADDED_TV("recently-added-tv", "Recently added shows"),
    RECENTLY_ADDED_MUSIC("recently-added-music", "Recently added music"),
    RECENTLY_ADDED_AUDIOBOOKS("recently-added-audiobooks", "Recently added audiobooks"),
    CONTINUE_READING("continue-reading", "Continue reading"),
    RECENTLY_ADDED_BOOKS("recently-added-books", "Recently added books"),
    BECAUSE_YOU_WATCHED("because-you-watched", "Because you watched"),
    GENRE_FAVORITES("genre-favorites", "Top rated in your genres"),
    UNFINISHED_SHOWS("unfinished-shows", "Unfinished shows"),
}

/** What users can add to their home screen. The prefixes are stored and sent, so they must not change. */
enum class PinnedRowType(
    val prefix: String,
) {
    COLLECTION("collection"),
    PLAYLIST("playlist"),

    /** What was added to the library last. */
    LIBRARY("library"),
}

/** The [HomeRow.id] of a row that the user has added, like `collection:abc`. */
data class PinnedRowId(
    val type: PinnedRowType,
    /** Of the collection, playlist or library. */
    val targetId: String,
) {
    override fun toString(): String = "${type.prefix}:$targetId"

    companion object {
        /** For each user. */
        const val MAX_COUNT = 20
        private const val MAX_TARGET_LENGTH = 64

        /** Null for all other rows. */
        fun parse(rowId: String): PinnedRowId? {
            val type = PinnedRowType.entries.find { it.prefix == rowId.substringBefore(':') } ?: return null
            val targetId = rowId.substringAfter(':', missingDelimiterValue = "")
            return PinnedRowId(type, targetId).takeIf { targetId.isNotBlank() && targetId.length <= MAX_TARGET_LENGTH }
        }
    }
}

/** A row of the home screen as the user wants it. Newer servers can have others than [HomeRowType] and [PinnedRowType]. */
@Serializable
data class HomeRow(
    val id: String,
    val title: String = "",
    val isHidden: Boolean = false,
) {
    /** Whether the user has added it and can remove it again. */
    val isPinned: Boolean get() = PinnedRowId.parse(id) != null
}

/** All rows in the order of the user. */
@Serializable
data class HomeLayout(
    val rows: List<HomeRow>,
)

/** Titles to choose from, several of them can belong to the same [HomeRow]. */
@Poko
@Serializable
class DiscoveryRow(
    /** The [HomeRow.id]. */
    val id: String,
    val title: String,
    val items: List<WatchlistItem>,
)

/** A title that was chosen by chance, everything is null when none fits. */
@Serializable
data class RandomTitle(
    /** Of the movie or show. */
    val metadataId: MetadataId? = null,
    /** The movie, or the next episode of the show. */
    val mediaLinkId: MediaLinkId? = null,
    val title: String? = null,
)
