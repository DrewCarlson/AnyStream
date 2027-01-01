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

import androidx.compose.runtime.Immutable
import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.presentation.core.ScreenModel
import anystream.presentation.newepisodes.toBadge
import anystream.routing.Routes

/** The root of the Library tab. */
data class LibrariesScreenModel(
    /** Null until they are known. */
    val libraries: List<LibraryTileModel>? = null,
    val lists: List<LibraryListModel> = emptyList(),
    /** The screen of the library if there is only one, which is shown instead of [libraries]. */
    val onlyLibrary: ScreenModel? = null,
    /** Whether the server didn't tell its libraries. */
    val hasFailed: Boolean = false,
    val isRefreshing: Boolean = false,
    val onRefresh: () -> Unit = {},
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

@Immutable
data class LibraryTileModel(
    val library: Library,
    /** Null until it is known. */
    val count: Int? = null,
    /** Of what was added last. */
    val coverIds: List<MetadataId> = emptyList(),
) {
    val countLabel: String? get() = count?.let(library::countLabel)
}

/** What users have besides the libraries. */
enum class LibraryList(
    val label: String,
    val route: Routes,
) {
    /** Its badge counts the new episodes. */
    NEW_EPISODES("Calendar", Routes.NewEpisodes),
    LIVE_TV("Live TV", Routes.LiveTv),
    WATCHLIST("Watchlist", Routes.Watchlist),
    REQUESTS("Requests", Routes.Requests),
    PLAYLISTS("Playlists", Routes.Playlists),
    MUSIC_PLAYLISTS("Music playlists", Routes.MusicPlaylists),
    PODCASTS("Podcasts", Routes.Podcasts),
    HISTORY("History", Routes.History),
    SAVED("Saved", Routes.Saved),
}

data class LibraryListModel(
    val list: LibraryList,
    /** What is new in it, like "3". */
    val badge: String? = null,
    /** [badge] in words. */
    val spokenBadge: String? = null,
    /** What is in it, like "4 titles, 12.0 GB". */
    val detail: String? = null,
)

/**
 * Only those that make sense with [libraries], which can be empty because they aren't known yet.
 *
 * @param newEpisodes how many weren't seen, null when the server doesn't tell.
 * @param canSave whether something can be saved on this platform.
 * @param saved what is on this device, null when there is nothing.
 * @param hasLiveTv whether the server isn't too old for it.
 * @param requests how many of the own ones have news, null when the user has none and can't have any.
 */
internal fun libraryLists(
    libraries: List<Library>,
    newEpisodes: Int?,
    canSave: Boolean,
    saved: String? = null,
    requests: Int? = null,
    hasLiveTv: Boolean = false,
): List<LibraryListModel> {
    val kinds = libraries.mapTo(mutableSetOf(), Library::mediaKind)
    val hasShows = kinds.isEmpty() || MediaKind.TV in kinds
    val hasVideos = hasShows || MediaKind.MOVIE in kinds
    return LibraryList.entries.mapNotNull { list ->
        when (list) {
            LibraryList.LIVE_TV -> LibraryListModel(list).takeIf { hasLiveTv && hasVideos }

            LibraryList.NEW_EPISODES -> newEpisodes?.takeIf { hasVideos }?.let { count ->
                val badge = count.toBadge()
                LibraryListModel(list, badge, badge?.let { "New episodes: $it" })
            }

            LibraryList.WATCHLIST, LibraryList.PLAYLISTS, LibraryList.HISTORY -> LibraryListModel(list).takeIf { hasVideos }

            LibraryList.REQUESTS -> requests?.let { count ->
                val badge = count.toBadge()
                LibraryListModel(list, badge, badge?.let { "Requests: $it" })
            }

            LibraryList.MUSIC_PLAYLISTS -> LibraryListModel(list).takeIf { MediaKind.MUSIC in kinds }

            LibraryList.PODCASTS -> LibraryListModel(list).takeIf { MediaKind.AUDIOBOOK in kinds }

            LibraryList.SAVED -> LibraryListModel(list, detail = saved).takeIf { canSave }
        }
    }
}
