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
package anystream.data

import anystream.models.Episode
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.api.UpNext
import anystream.models.isComplete
import kotlin.time.Instant

/** Specials (season 0) come last. */
internal val EPISODE_ORDER: Comparator<Episode> = compareBy({ it.seasonNumber == 0 }, Episode::seasonNumber, Episode::number)

private fun Episode.toUpNext(
    files: List<MediaLink>,
    state: PlaybackState?,
): UpNext {
    val file = files.first()
    return UpNext(this, file.id, state?.takeIf { it.mediaLinkId == file.id })
}

/** What a user has done with the episodes of a show. */
private class ViewingHistory(
    playbackStates: List<PlaybackState>,
    private val watchedAt: Map<MetadataId, Instant>,
) {
    val states: Map<MetadataId, PlaybackState> = playbackStates.latestByEpisode()

    private fun lastActivity(episode: Episode): Instant? = listOfNotNull(states[episode.id]?.updatedAt, watchedAt[episode.id]).maxOrNull()

    /** A complete one is only marked as watched once its player is closed. */
    fun isFinished(episode: Episode): Boolean =
        states[episode.id]?.isComplete == true || watchedAt[episode.id].let { it != null && it == lastActivity(episode) }

    /** The one that was watched last, null when it was none of the [episodes], which are in their order. */
    fun findLast(episodes: List<Episode>): Episode? =
        episodes
            .filter { lastActivity(it) != null }
            // Episodes that were marked together have the same time.
            .asReversed()
            .maxByOrNull { lastActivity(it)!! }
}

private fun List<PlaybackState>.latestByEpisode(): Map<MetadataId, PlaybackState> =
    groupBy(PlaybackState::metadataId).mapValues { (_, states) -> states.maxBy { it.updatedAt } }

/**
 * The first of [episodes] that has a file.
 *
 * @param mediaLinks in the order of [anystream.db.MediaLinkDao.inPlayingOrder].
 */
internal fun findPlayable(
    episodes: List<Episode>,
    mediaLinks: List<MediaLink>,
    playbackStates: List<PlaybackState>,
): UpNext? {
    val links = mediaLinks.groupBy(MediaLink::metadataId)
    val episode = episodes.firstOrNull { it.id in links } ?: return null
    return episode.toUpNext(links.getValue(episode.id), playbackStates.latestByEpisode()[episode.id])
}

/**
 * What to play in the season [seasonId], or in the whole show, after what was watched last.
 *
 * @param mediaLinks in the order of [anystream.db.MediaLinkDao.inPlayingOrder].
 */
internal fun findUpNext(
    episodes: List<Episode>,
    mediaLinks: List<MediaLink>,
    playbackStates: List<PlaybackState>,
    watchedAt: Map<MetadataId, Instant>,
    seasonId: MetadataId? = null,
): UpNext? {
    val links = mediaLinks.groupBy(MediaLink::metadataId)
    val playable = episodes.sortedWith(EPISODE_ORDER).filter { it.id in links }
    val candidates = if (seasonId == null) playable else playable.filter { it.seasonId == seasonId }

    fun upNext(
        episode: Episode,
        state: PlaybackState? = null,
    ): UpNext = episode.toUpNext(links.getValue(episode.id), state)

    val history = ViewingHistory(playbackStates, watchedAt)
    val states = history.states

    val hasRegularEpisodes = candidates.any { it.seasonNumber != 0 }
    val last = candidates
        // A show continues with its regular episodes after a special.
        .filterNot { hasRegularEpisodes && it.seasonNumber == 0 && history.isFinished(it) }
        .let(history::findLast)
        ?: return candidates.firstOrNull()?.let { upNext(it) }
    if (!history.isFinished(last)) {
        // A file with several episodes has the same position for all of them.
        val state = states.getValue(last.id)
        return upNext(candidates.first { states[it.id]?.id == state.id }, state)
    }
    val following = playable
        .drop(playable.indexOf(last) + 1)
        // A show doesn't continue with its specials.
        .filter { (it.seasonNumber == 0) == (last.seasonNumber == 0) }
    // What was watched before is only repeated when nothing else is left.
    val next = following.firstOrNull { it.id !in watchedAt } ?: following.firstOrNull()
    return upNext(next ?: candidates.firstOrNull { it.id !in watchedAt } ?: candidates.first(), next?.let { states[it.id] })
}

/** The next regular episode of a show that a user hasn't seen, whether it's here or not. */
class NextUnseen(
    val episode: Episode,
    /** Null without a file. */
    val mediaLinkId: MediaLinkId?,
)

/**
 * In the same order as [findUpNext].
 *
 * @param mediaLinks in the order of [anystream.db.MediaLinkDao.inPlayingOrder].
 * @param findExpected those without a file that can still come, only asked for when nothing follows what was watched last.
 */
internal suspend fun findNextUnseen(
    episodes: List<Episode>,
    mediaLinks: List<MediaLink>,
    playbackStates: List<PlaybackState>,
    watchedAt: Map<MetadataId, Instant>,
    findExpected: suspend (List<Episode>) -> Set<MetadataId>,
): NextUnseen? {
    val links = mediaLinks.groupBy(MediaLink::metadataId)
    val regular = episodes.filter { it.seasonNumber != 0 }.sortedWith(EPISODE_ORDER)
    val history = ViewingHistory(playbackStates, watchedAt)
    val last = history.findLast(regular)
    val next = when {
        last == null -> null
        history.isFinished(last) -> regular.drop(regular.indexOf(last) + 1).firstOrNull { it.id !in watchedAt }
        else -> regular.first { history.states[it.id]?.id == history.states.getValue(last.id).id }
    }
    val episode = next ?: run {
        val unseen = regular.filter { it != last && it.id !in watchedAt }
        val expected = if (unseen.isEmpty()) emptySet() else findExpected(unseen)
        unseen.firstOrNull { it.id in links || it.id in expected }
    }
    return episode?.let { NextUnseen(it, links[it.id]?.first()?.id) }
}
