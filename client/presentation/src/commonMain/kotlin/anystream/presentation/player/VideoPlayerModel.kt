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
package anystream.presentation.player

import anystream.client.downloads.Downloads
import anystream.models.MediaLinkId
import anystream.models.UserListId
import anystream.models.api.TvPlayback
import anystream.presentation.core.ScreenModel
import kotlin.time.Duration

data class VideoPlayerModel(
    val mediaLinkId: MediaLinkId,
    /** Where the next title comes from, else it is the next episode. */
    val playlistId: UserListId?,
    /** Titles that can be played without the server, null when this platform can't download. */
    val downloads: Downloads? = null,
    /** Where to start instead of the last position. */
    val startAt: Duration? = null,
    /** What is on when a channel is played. */
    val airing: TvPlayback? = null,
    /** Has to be called with everything else that is played of a channel. Returns false when the user has left it. */
    val onTune: (TvPlayback) -> Boolean = { false },
    val onClose: () -> Unit,
    val onPlayEpisode: (mediaLinkId: MediaLinkId) -> Unit,
    /** Plays something that has nothing to do with the playlist. */
    val onPlayOther: (mediaLinkId: MediaLinkId) -> Unit,
) : ScreenModel
