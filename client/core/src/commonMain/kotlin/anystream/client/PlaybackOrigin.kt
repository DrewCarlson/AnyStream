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
package anystream.client

import anystream.models.MediaLinkId
import anystream.models.PlaybackSource
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import kotlin.time.Duration

/** Where a [PlaybackSource] comes from: the server, or this device. */
interface PlaybackOrigin {
    /** Whether the server still delivers [source], otherwise trying another method doesn't help. */
    suspend fun isReachable(source: PlaybackSource): Boolean

    /** @param track of a [PlaybackSource], with a url. */
    suspend fun getSubtitles(
        track: SubtitleTrack,
        position: Duration,
    ): SubtitleCues

    /**
     * The pictures for seeking, null when they can't be loaded, as playback works without them.
     *
     * @param url of a [PlaybackSource.previewsUrl].
     */
    suspend fun getPreviews(url: String): SeekPreviews?

    /** Use [choice] the next time, too. */
    suspend fun rememberTracks(
        mediaLinkId: MediaLinkId,
        token: String,
        choice: TrackChoice,
    )
}
