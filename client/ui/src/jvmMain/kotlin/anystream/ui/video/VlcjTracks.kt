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
package anystream.ui.video

import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val SELECT_TIMEOUT = 2.seconds
private val DECODE_TIMEOUT = 10.seconds

/** What VLC does with the current media. */
internal data class VlcjTracks(
    val hasLength: Boolean,
    val isVideoSelected: Boolean,
    val isAudioSelected: Boolean,
    val displayedPictures: Int,
    val decodedAudio: Int,
)

/**
 * VLC doesn't report tracks it can't play. It selects no track without a decoder,
 * and a video decoder that fails shows no pictures. All audio given to a decoder counts
 * as decoded, also silence and without an audio device.
 *
 * @param played how much was played, without seeking, buffering and pauses.
 * @return whether the expected tracks play, or null when that isn't known yet.
 */
internal fun VlcjTracks.playAsExpected(
    source: PlaybackSource,
    played: Duration,
): Boolean? {
    val isVideoMissing = source.hasVideo && displayedPictures == 0
    val isAudioMissing = source.hasAudio && decodedAudio == 0
    // VLC ignores the start position and all seeking in files without a length.
    val isStuck = source.method == PlaybackMethod.DIRECT && !hasLength
    if (!isVideoMissing && !isAudioMissing && !isStuck) return true
    // There is no other method to try, playing silently is better than an error.
    val canPlaySilently = source.method == null || source.method == PlaybackMethod.HLS_FULL
    if (!isVideoMissing && canPlaySilently) return null
    val isUnselected = (isVideoMissing && !isVideoSelected) || (isAudioMissing && !isAudioSelected)
    val timeout = if (isStuck || isUnselected) SELECT_TIMEOUT else DECODE_TIMEOUT
    return if (played >= timeout) false else null
}
