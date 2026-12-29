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
import anystream.client.util.CommandFeedback
import anystream.models.Episode
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.TvSeason
import anystream.models.UserMediaState
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaRequest
import anystream.presentation.collection.CollectionPickerModel
import anystream.presentation.core.ScreenModel
import anystream.presentation.downloads.DownloadActionModel
import anystream.presentation.downloads.KeepEpisodesModel
import anystream.presentation.manage.ManagementModel
import anystream.presentation.model.MenuOptionModel
import anystream.presentation.newepisodes.FollowModel
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.prepared.PreparedVersionsModel
import anystream.presentation.problem.ProblemFormModel
import anystream.presentation.requests.RequestReleasesModel
import anystream.presentation.requests.TitleStatusModel
import anystream.presentation.subtitles.SubtitleFinderModel
import kotlin.time.Duration

sealed interface MediaScreenModel : ScreenModel {
    data object Loading : MediaScreenModel

    data class Loaded(
        val response: MediaLookupResponse,
        val menuOptions: List<MenuOptionModel>,
        val management: ManagementModel = ManagementModel(),
        /** Null when the library has no file for this title. */
        val play: PlayModel?,
        /** How a movie or show gets here, and how to request it. Null where the page finds it out itself. */
        val status: TitleStatusModel? = null,
        /** Chooses a release for the request of the user, null for those who can't. */
        val onChooseRelease: (() -> Unit)? = null,
        /** Shown while a release is chosen for the request. */
        val releases: RequestReleasesModel? = null,
        /** The seasons of a show. */
        val seasons: List<TvSeason> = emptyList(),
        /** One of the [seasons] with its episodes. */
        val seasonEpisodes: SeasonEpisodesModel? = null,
        /** The episodes of a season. */
        val episodes: List<EpisodeModel> = emptyList(),
        /** The neighbors of an episode. */
        val previousEpisode: Episode? = null,
        val nextEpisode: Episode? = null,
        val details: MediaDetailsModel = response.toDetails(),
        /** Of the page that was here before, until the server has its own. */
        val earlierPictures: TitlePictures? = null,
        /** Like [earlierPictures], see [anystream.presentation.requests.TitleStatusProps.knownRequest]. */
        val earlierRequest: MediaRequest? = null,
        /** What the user has watched, for all titles that are shown. Empty for older servers. */
        val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
        /** Null when the title can't be marked as watched. */
        val isWatched: Boolean? = null,
        /** Mark this title or one of its episodes, null when the server can't. */
        val onSetWatched: ((mediaId: MetadataId, isWatched: Boolean) -> Unit)? = null,
        /** Null when it can't be added, like seasons and episodes. */
        val isInWatchlist: Boolean? = null,
        val onSetInWatchlist: (Boolean) -> Unit = {},
        /** Null when it can't be downloaded. */
        val download: DownloadActionModel? = null,
        /** Only for shows on devices that can download. */
        val keepEpisodes: KeepEpisodesModel? = null,
        /** To add the title to a playlist, or its episodes. */
        val onAddToPlaylist: () -> Unit = {},
        /** Shown while a playlist is chosen. */
        val playlistPicker: PlaylistPickerModel? = null,
        /** What the user thinks of it, null when it can't be rated. */
        val personalRating: PersonalRating? = null,
        /** Null takes the rating back. */
        val onRate: (Int?) -> Unit = {},
        val collections: List<MediaCollection> = emptyList(),
        /** Null when the user can't. */
        val onAddToCollection: (() -> Unit)? = null,
        /** Shown while a collection is chosen. */
        val collectionPicker: CollectionPickerModel? = null,
        /** Shown while the user looks for subtitles of the file to play. */
        val subtitleFinder: SubtitleFinderModel? = null,
        val onSubtitleFinderClosed: () -> Unit = {},
        /** Shown while somebody manages the versions that are converted in advance. */
        val preparedVersions: PreparedVersionsModel? = null,
        /** Shown while somebody chooses how the episodes of a show are arranged. */
        val episodeOrders: EpisodeOrdersModel? = null,
        /** Null when it can't be followed. */
        val follow: FollowModel? = null,
        val onReportProblem: () -> Unit = {},
        /** Shown while a problem is reported. */
        val problemForm: ProblemFormModel? = null,
        /** Plays from the beginning, null when it would do that anyway. */
        val onStartOver: (() -> Unit)? = null,
        /** Play the episodes of a show by chance, null for other titles. */
        val onPlayRandomEpisode: (() -> Unit)? = null,
        val onShuffle: (() -> Unit)? = null,
        /** Marks all episodes before this one, null when there are none or the server can't. */
        val onMarkPreviousWatched: (() -> Unit)? = null,
        /** Choose the file to play. */
        val onSelectFile: (MediaLinkId) -> Unit = {},
        /** The address of this title in the web client, for everyone who can use the server. */
        val shareUrl: String? = null,
        /** Only for movies, null without chapters that have pictures. */
        val scenes: SceneListModel? = null,
        val feedback: CommandFeedback? = null,
        val onFeedbackShown: () -> Unit = {},
    ) : MediaScreenModel {
        /** Both marks are possible for what was started. */
        val canMarkWatched: Boolean get() = canMark(userStates[details.mediaId]?.canMarkWatched ?: (isWatched == false))
        val canMarkUnwatched: Boolean get() = canMark(userStates[details.mediaId]?.canMarkUnwatched ?: (isWatched == true))

        private fun canMark(isPossible: Boolean): Boolean = isPossible && isWatched != null && onSetWatched != null
    }

    /** It was removed, or the user may not see it. */
    data object NotFound : MediaScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : MediaScreenModel
}

/** What the main button of a title does. */
data class PlayModel(
    val mediaLinkId: MediaLinkId,
    val label: String,
    val progress: Float?,
    val remaining: Duration?,
    /** The movie or episode that continues where it was left, null when it starts at the beginning. */
    val resumedId: MetadataId? = null,
    /** How long it takes from the position, or all of it. Null when that isn't known. */
    val timeLeft: Duration? = remaining,
)

@Immutable
data class EpisodeModel(
    val episode: Episode,
    /** The file to play, null when the library has none. */
    val mediaLinkId: MediaLinkId?,
    val runtime: Duration?,
    val progress: Float?,
    val isWatched: Boolean,
    /** Null when it isn't on this device. */
    val download: EpisodeDownloadModel? = null,
    /** Both marks are possible for what was started. */
    val canMarkWatched: Boolean = !isWatched || progress != null,
    val canMarkUnwatched: Boolean = isWatched || progress != null,
    /** How far its download on the server is, like "Downloading · 43%". Only without a file. */
    val status: String? = null,
)

data class EpisodeDownloadModel(
    val label: String,
    val isComplete: Boolean,
)
