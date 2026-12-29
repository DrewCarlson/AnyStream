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

import androidx.compose.runtime.Immutable
import anystream.models.Episode
import anystream.models.MediaItem
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.PersonalRating
import anystream.models.PlaybackState
import anystream.models.TvShow
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookProgress
import anystream.models.api.CollectionItem
import anystream.models.api.NextUp
import anystream.models.api.PlaylistItem
import anystream.models.api.WatchlistItem
import anystream.models.asFriendlyString
import anystream.models.completedPercent
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.mediaState
import anystream.presentation.audiobook.playedShare
import anystream.presentation.audiobook.seriesLabel
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** A movie, show, episode or audiobook in a row, grid or list. */
@Immutable
data class MediaCardModel(
    val metadataId: MetadataId,
    val title: String,
    val subtitle: String? = null,
    /** The show of an episode, whose image can stand in for a missing one. */
    val showId: MetadataId? = null,
    /** Shows have none, the one to play is only known on their own screen. */
    val mediaLinkId: MediaLinkId? = null,
    val state: UserMediaState? = null,
    val remaining: Duration? = null,
    val actions: List<MediaCardAction> = emptyList(),
    /** Then the player for music plays it, which finds the file and position itself. */
    val isAudiobook: Boolean = false,
    /** Like "S1 E2", what is left of [subtitle] when there is little room. */
    val episodeLabel: String? = null,
    /** Whether there is a logo for [titleId], only known on the home screen. */
    val hasLogo: Boolean = false,
) {
    /** The page to open for more about it, whose backdrop and logo also belong to an episode. */
    val titleId: MetadataId get() = showId ?: metadataId

    /** Plays or resumes it, null for shows and titles without a file. */
    val play: MediaCardAction.Play? get() = actions.filterIsInstance<MediaCardAction.Play>().firstOrNull()

    /** Like "24 min left", null when nothing was started. */
    val remainingLabel: String?
        get() = remaining?.let { if (it < 1.minutes) "Less than a minute left" else "${it.asFriendlyString()} left" }

    /** What to tell next to the title, for example "S1 E2 · Pilot" and "24 min left". */
    val facts: List<String> get() = listOfNotNull(subtitle, remainingLabel)

    /** The [facts] in one line that isn't cut off before its end, like "S1 E2 · 24 min left". */
    val shortFacts: String?
        get() = remainingLabel?.let { listOfNotNull(episodeLabel ?: subtitle, it).joinToString(" · ") } ?: subtitle
}

sealed interface MediaCardAction {
    val label: String

    data class Play(
        val mediaLinkId: MediaLinkId,
        override val label: String,
    ) : MediaCardAction

    data class Open(
        val metadataId: MetadataId,
        override val label: String,
    ) : MediaCardAction

    /** Changes the playlist or collection that shows the title. */
    data class EditPlaylist(
        val metadataId: MetadataId,
        val edit: PlaylistEdit,
        override val label: String = edit.label,
    ) : MediaCardAction

    /** Changes what is stored about the user. */
    sealed interface Change : MediaCardAction {
        val metadataId: MetadataId
    }

    data class SetWatched(
        override val metadataId: MetadataId,
        val isWatched: Boolean,
    ) : Change {
        override val label: String = if (isWatched) "Mark as watched" else "Mark as unwatched"
    }

    /** Forgets the position and plays [mediaLinkId]. */
    data class StartOver(
        override val metadataId: MetadataId,
        val mediaLinkId: MediaLinkId,
        /** Stays as it is. */
        val isWatched: Boolean,
    ) : Change {
        override val label: String = "Start over"
    }

    /** Only movies and shows can be in there. */
    data class SetInWatchlist(
        override val metadataId: MetadataId,
        val isInWatchlist: Boolean,
    ) : Change {
        override val label: String = if (isInWatchlist) "Add to watchlist" else "Remove from watchlist"
    }

    /** Only movies and shows, null forgets it. */
    data class SetRating(
        override val metadataId: MetadataId,
        val rating: Int?,
    ) : Change {
        override val label: String = if (rating == null) "Remove rating" else "Rate ${PersonalRating.describe(rating)}"
    }

    /** For episodes [metadataId] is the show. */
    data class RemoveFromWatching(
        override val metadataId: MetadataId,
        override val label: String,
    ) : Change
}

enum class PlaylistEdit(
    val label: String,
) {
    MOVE_UP("Move up"),
    MOVE_DOWN("Move down"),
    MOVE_TO_TOP("Move to top"),
    MOVE_TO_END("Move to bottom"),
    REMOVE("Remove from playlist"),
}

/** What can be done with the title at [index] in a list of [size] titles. */
fun playlistEdits(
    index: Int,
    size: Int,
    canMoveToEnd: Boolean = index < size - 2,
): List<PlaylistEdit> =
    listOfNotNull(
        PlaylistEdit.MOVE_UP.takeIf { index > 0 },
        PlaylistEdit.MOVE_DOWN.takeIf { index < size - 1 },
        PlaylistEdit.MOVE_TO_TOP.takeIf { index > 1 },
        PlaylistEdit.MOVE_TO_END.takeIf { canMoveToEnd },
        PlaylistEdit.REMOVE,
    )

/** Returns the new position in a list of [size] titles, null for one that doesn't exist. The menu can be older than the list. */
internal fun PlaylistEdit.targetOf(
    index: Int,
    size: Int,
): Int? =
    when (this) {
        PlaylistEdit.MOVE_TO_TOP -> 0
        PlaylistEdit.MOVE_UP -> index - 1
        PlaylistEdit.MOVE_DOWN -> index + 1
        PlaylistEdit.MOVE_TO_END -> size - 1
        PlaylistEdit.REMOVE -> null
    }.takeIf { it in 0..<size }

/** For screen readers, null when there is nothing to tell. */
val UserMediaState.description: String?
    get() {
        val progress = progress
        val unwatchedCount = unwatchedCount
        return when {
            progress != null -> "${(progress * 100).roundToInt()}% watched"
            isWatched -> "Watched"
            unwatchedCount == 1 -> "1 unwatched episode"
            unwatchedCount != null -> "$unwatchedCount unwatched episodes"
            else -> null
        }
    }

internal val Episode.label: String
    get() = "S$seasonNumber E$number"

/**
 * What users have watched of the titles in one response.
 * Older servers send nothing and can't change it either.
 */
internal class CardFactory(
    private val states: Map<MetadataId, UserMediaState>,
) {
    fun movie(
        movie: Movie,
        mediaLinkId: MediaLinkId?,
        subtitle: String? = movie.releaseYear,
    ): MediaCardModel = card(movie.id, movie.title, subtitle, mediaLinkId, isShow = false)

    fun show(
        show: TvShow,
        subtitle: String? = show.releaseYear,
    ): MediaCardModel = card(show.id, show.name, subtitle, mediaLinkId = null, isShow = true)

    fun suggestion(item: WatchlistItem): MediaCardModel? = item.movie?.let { movie(it, item.mediaLinkId) } ?: item.tvShow?.let { show(it) }

    fun watchlistItem(item: WatchlistItem): MediaCardModel? {
        val card = suggestion(item) ?: return null
        return card.copy(actions = card.actions + MediaCardAction.SetInWatchlist(card.metadataId, false))
    }

    /**
     * @param index of [size] titles that were loaded.
     * @param canMoveToEnd whether another one follows after the next.
     */
    fun collectionItem(
        item: CollectionItem,
        index: Int,
        size: Int,
        canMoveToEnd: Boolean,
        canEdit: Boolean,
    ): MediaCardModel? {
        val card = item.movie?.let { movie(it, item.mediaLinkId) } ?: item.tvShow?.let { show(it) } ?: return null
        if (!canEdit) return card
        val edits = playlistEdits(index, size, canMoveToEnd).map { edit ->
            val label = if (edit == PlaylistEdit.REMOVE) "Remove from collection" else edit.label
            MediaCardAction.EditPlaylist(card.metadataId, edit, label)
        }
        return card.copy(actions = card.actions + edits)
    }

    fun libraryItem(item: MediaItem): MediaCardModel {
        val isShow = item.mediaType == MediaType.TV_SHOW
        return card(item.mediaId, item.contentTitle, item.releaseYear, item.playableMediaLink?.id.takeUnless { isShow }, isShow)
    }

    private fun card(
        id: MetadataId,
        title: String,
        subtitle: String?,
        mediaLinkId: MediaLinkId?,
        isShow: Boolean,
    ) = MediaCardModel(
        metadataId = id,
        title = title,
        subtitle = subtitle,
        mediaLinkId = mediaLinkId,
        state = states[id],
        actions = listOfNotNull(mediaLinkId?.let { play(it, isResumed = states[id]?.progress != null) }) +
            changeWatched(id, isShow),
    )

    /** The episode by its own name, like in search results. */
    fun episode(
        episode: Episode,
        show: TvShow,
        mediaLink: MediaLink?,
    ) = MediaCardModel(
        metadataId = episode.id,
        title = episode.name,
        subtitle = "${show.name} · ${episode.label}",
        showId = show.id,
        mediaLinkId = mediaLink?.id,
        state = states[episode.id],
        actions = listOfNotNull(
            mediaLink?.let { play(it.id, isResumed = states[episode.id]?.progress != null) },
            MediaCardAction.Open(show.id, "Go to show"),
        ) + changeWatched(episode.id),
    )

    /** @param index in the playlist of [size] titles. */
    fun playlistItem(
        item: PlaylistItem,
        index: Int,
        size: Int,
    ): MediaCardModel {
        val id = item.metadataId
        val episode = item.episode
        val edits = playlistEdits(index, size)
        return MediaCardModel(
            metadataId = id,
            title = item.title,
            subtitle = episode?.run { "$show · S$seasonNumber E$number" } ?: item.year?.toString(),
            showId = episode?.showId,
            mediaLinkId = item.mediaLinkId,
            state = states[id],
            actions = listOfNotNull(
                item.mediaLinkId?.let { play(it, isResumed = states[id]?.progress != null) },
                episode?.let { MediaCardAction.Open(it.showId, "Go to show") },
                MediaCardAction.Open(id, if (episode == null) "Go to movie" else "Go to episode"),
            ) + changeWatched(id) + edits.map { MediaCardAction.EditPlaylist(id, it) },
        )
    }

    fun resumedMovie(
        movie: Movie,
        playbackState: PlaybackState,
    ) = MediaCardModel(
        metadataId = movie.id,
        title = movie.title,
        subtitle = movie.releaseYear,
        mediaLinkId = playbackState.mediaLinkId,
        state = states[movie.id].resumedAt(playbackState),
        remaining = playbackState.remaining,
        actions = listOfNotNull(
            play(playbackState.mediaLinkId, isResumed = true),
            startOver(movie.id, playbackState.mediaLinkId),
            MediaCardAction.Open(movie.id, "Go to movie"),
        ) + changeWatched(movie.id, state = states[movie.id].resumedAt(playbackState)) + removeFromWatching(movie.id),
    )

    fun audiobook(book: Audiobook) =
        MediaCardModel(
            metadataId = book.id,
            title = book.title,
            subtitle = book.seriesLabel.takeIf { book.progress == null } ?: book.authorNames.ifEmpty { null },
            state = book.mediaState,
            remaining = book.progress
                ?.takeUnless(AudiobookProgress::isFinished)
                ?.let { book.duration - it.position }
                ?.takeIf(Duration::isPositive),
            isAudiobook = true,
        )

    fun resumedEpisode(
        episode: Episode,
        show: TvShow,
        playbackState: PlaybackState,
    ) = nextEpisode(episode, show, playbackState.mediaLinkId, playbackState)

    fun nextUp(nextUp: NextUp): MediaCardModel = nextUp.upNext.run { nextEpisode(episode, nextUp.show, mediaLinkId, playbackState) }

    private fun nextEpisode(
        episode: Episode,
        show: TvShow,
        mediaLinkId: MediaLinkId,
        playbackState: PlaybackState?,
        state: UserMediaState? = if (playbackState == null) states[episode.id] else states[episode.id].resumedAt(playbackState),
    ) = MediaCardModel(
        metadataId = episode.id,
        title = show.name,
        subtitle = "${episode.label} · ${episode.name}",
        episodeLabel = episode.label,
        showId = show.id,
        mediaLinkId = mediaLinkId,
        state = state,
        remaining = playbackState?.remaining,
        actions = listOfNotNull(
            play(mediaLinkId, isResumed = playbackState != null),
            if (playbackState == null) null else startOver(episode.id, mediaLinkId),
            MediaCardAction.Open(show.id, "Go to show"),
            MediaCardAction.Open(episode.id, "Go to episode"),
        ) + changeWatched(episode.id, state = state) + removeFromWatching(show.id),
    )

    private fun play(
        mediaLinkId: MediaLinkId,
        isResumed: Boolean,
    ) = MediaCardAction.Play(mediaLinkId, if (isResumed) "Resume" else "Play")

    private fun startOver(
        id: MetadataId,
        mediaLinkId: MediaLinkId,
    ) = if (states.isEmpty()) null else MediaCardAction.StartOver(id, mediaLinkId, isWatched = states[id]?.isWatched == true)

    private fun changeWatched(
        id: MetadataId,
        isShow: Boolean = false,
        state: UserMediaState? = states[id],
    ): List<MediaCardAction> {
        // There is nothing to mark in a show without any file.
        if (states.isEmpty() || (isShow && state?.unwatchedCount == null)) return emptyList()
        val current = state ?: UserMediaState()
        return listOfNotNull(
            MediaCardAction.SetWatched(id, true).takeIf { current.canMarkWatched },
            MediaCardAction.SetWatched(id, false).takeIf { current.canMarkUnwatched },
        )
    }

    private fun removeFromWatching(id: MetadataId): List<MediaCardAction> =
        if (states.isEmpty()) emptyList() else listOf(MediaCardAction.RemoveFromWatching(id, "Remove from Continue watching"))
}

private fun UserMediaState?.resumedAt(playbackState: PlaybackState): UserMediaState =
    (this ?: UserMediaState()).copy(progress = playbackState.progress, isPartlyWatched = playbackState.progress == null)

private val PlaybackState.progress: Float?
    get() = if (runtime.isPositive()) completedPercent else null

private val PlaybackState.remaining: Duration?
    get() = (runtime - position).takeIf(Duration::isPositive)
