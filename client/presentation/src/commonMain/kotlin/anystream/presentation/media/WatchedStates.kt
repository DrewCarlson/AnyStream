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
package anystream.presentation.media

import anystream.models.Episode
import anystream.models.MediaCollection
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.TvSeason
import anystream.models.UserMediaState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse

/** What the user has watched, empty when the server is too old to tell. */
internal val MediaLookupResponse.watchedStates: Map<MetadataId, UserMediaState>
    get() = when (this) {
        is MovieResponse -> userStates
        is TvShowResponse -> userStates
        is SeasonResponse -> userStates
        is EpisodeResponse -> userStates
    }

/** Null for what can't be in there, and when the server is too old. */
internal val MediaLookupResponse.inWatchlist: Boolean?
    get() = when (this) {
        is MovieResponse -> inWatchlist
        is TvShowResponse -> inWatchlist
        is SeasonResponse, is EpisodeResponse -> null
    }

/** Null for what can't be rated, and when the server is too old. */
internal val MediaLookupResponse.personalRating: PersonalRating?
    get() = when (this) {
        is MovieResponse -> personalRating
        is TvShowResponse -> personalRating
        is SeasonResponse, is EpisodeResponse -> null
    }

/** Null for what can't be in there, and when the server is too old. */
internal val MediaLookupResponse.collections: List<MediaCollection>?
    get() = when (this) {
        is MovieResponse -> collections
        is TvShowResponse -> collections
        is SeasonResponse, is EpisodeResponse -> null
    }

/** Whether a change of one of [ids] is also one of this episode. Specials only belong to their season. */
internal fun Episode.isPartOf(ids: Set<MetadataId>): Boolean = id in ids || seasonId in ids || (seasonNumber > 0 && showId in ids)

/** The states after [changes], as far as they can be told without the server. */
internal fun MediaLookupResponse.watchedStatesWith(changes: List<WatchedChanges.Entry>): Map<MetadataId, UserMediaState> {
    val loaded = watchedStates
    if (loaded.isEmpty() || changes.isEmpty()) return loaded
    val states = loaded.toMutableMap()

    fun change(
        id: MetadataId,
        entry: WatchedChanges.Entry,
    ) {
        states[id] = entry.applyTo(states[id] ?: UserMediaState())
    }

    /**
     * Seasons and shows without files stay neither watched nor unwatched.
     *
     * @param parts the episodes or seasons in it, null when all were marked.
     */
    fun setCount(
        id: MetadataId,
        count: Int?,
        parts: List<MetadataId>? = null,
    ) {
        if (loaded[id]?.unwatchedCount == null) return
        val partStates = parts.orEmpty().mapNotNull(states::get)
        val isStarted = partStates.any { it.progress != null || it.isPartlyWatched }
        val isPartlyWatched = isStarted || (count != 0 && partStates.any(UserMediaState::isWatched))
        states[id] = UserMediaState(unwatchedCount = count, isPartlyWatched = isPartlyWatched)
    }

    changes.forEach { entry ->
        val id = entry.change.metadataId
        val mark = entry.change as? MediaCardAction.SetWatched
        when (this) {
            is MovieResponse -> {
                if (id == movie.id) change(id, entry)
            }

            is EpisodeResponse -> {
                if (episode.isMarkedBy(entry, hasFile = mediaLinks.isNotEmpty())) change(episode.id, entry)
            }

            is TvShowResponse -> {
                val marked = seasons.filter { it.id == id || (id == tvShow.id && it.seasonNumber > 0) }
                if (mark == null || (id != tvShow.id && marked.isEmpty())) return@forEach
                val markedCount = marked.filter { it.seasonNumber > 0 }.sumOf { states[it.id]?.unwatchedCount ?: 0 }
                marked.forEach { setCount(it.id, 0.takeIf { mark.isWatched }) }
                when {
                    id == tvShow.id -> {
                        setCount(id, 0.takeIf { mark.isWatched })
                    }

                    marked.any { it.seasonNumber > 0 } -> {
                        setCount(
                            id = tvShow.id,
                            count = states[tvShow.id]?.unwatchedCount?.minus(markedCount).takeIf { mark.isWatched },
                            parts = seasons.filter { it.seasonNumber > 0 }.map(TvSeason::id),
                        )
                    }
                }
            }

            is SeasonResponse -> {
                episodes
                    .filter { it.isMarkedBy(entry, hasFile = it.id in mediaLinkMap) }
                    .forEach { change(it.id, entry) }
                val playable = episodes.map(Episode::id).filter { it in mediaLinkMap }
                setCount(season.id, playable.count { states[it]?.isWatched != true }, playable)
            }
        }
    }
    return states
}

/** Marking a season or show as watched leaves out episodes that are still to come, like the server does. */
private fun Episode.isMarkedBy(
    entry: WatchedChanges.Entry,
    hasFile: Boolean,
): Boolean {
    val markedId = entry.change.metadataId
    if (!isPartOf(setOf(markedId))) return false
    val isWatched = (entry.change as? MediaCardAction.SetWatched)?.isWatched == true
    return id == markedId || !isWatched || hasFile || airDate?.let { it <= entry.time } == true
}
