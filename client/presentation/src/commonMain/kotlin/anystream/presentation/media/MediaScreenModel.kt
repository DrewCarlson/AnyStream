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

import anystream.client.util.CommandFeedback
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.TvSeason
import anystream.models.api.MediaLookupResponse
import anystream.presentation.core.ScreenModel
import anystream.presentation.model.MenuOptionModel
import kotlin.time.Duration

sealed interface MediaScreenModel : ScreenModel {
    data object Loading : MediaScreenModel

    data class Loaded(
        val response: MediaLookupResponse,
        val menuOptions: List<MenuOptionModel>,
        val play: PlayModel,
        /** The seasons of a show. */
        val seasons: List<TvSeason> = emptyList(),
        /** The episodes of a season. */
        val episodes: List<EpisodeModel> = emptyList(),
        /** The neighbors of an episode, added once they are known. */
        val previousEpisode: Episode? = null,
        val nextEpisode: Episode? = null,
        val feedback: CommandFeedback? = null,
        val onFeedbackShown: () -> Unit = {},
    ) : MediaScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : MediaScreenModel
}

/** What the main button of a title does. */
sealed interface PlayModel {
    data object Loading : PlayModel

    data class Ready(
        val mediaLinkId: MediaLinkId,
        val label: String,
        val progress: Float?,
        val remaining: Duration?,
    ) : PlayModel

    /** The library has no file for this title. */
    data object Unavailable : PlayModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : PlayModel
}

data class EpisodeModel(
    val episode: Episode,
    /** The file to play, null when the library has none. */
    val mediaLinkId: MediaLinkId?,
    val runtime: Duration?,
    val progress: Float?,
)
