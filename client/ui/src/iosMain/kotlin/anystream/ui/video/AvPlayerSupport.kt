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
import platform.AVFoundation.*
import platform.Foundation.NSError
import platform.Foundation.NSOSStatusErrorDomain
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSUnderlyingErrorKey
import platform.VideoToolbox.kVTCouldNotFindVideoDecoderErr
import platform.VideoToolbox.kVTVideoDecoderBadDataErr
import platform.VideoToolbox.kVTVideoDecoderMalfunctionErr
import platform.VideoToolbox.kVTVideoDecoderUnsupportedDataFormatErr

private val FORMAT_ERRORS = setOf(
    AVErrorDecodeFailed,
    AVErrorInvalidSourceMedia,
    AVErrorFileFormatNotRecognized,
    AVErrorFileFailedToParse,
    AVErrorDecoderNotFound,
    AVErrorOperationNotSupportedForAsset,
    AVErrorIncompatibleAsset,
    AVErrorFailedToParse,
    AVErrorUndecodableMediaData,
    AVErrorFormatUnsupported,
)

private val DECODER_ERRORS = setOf(
    kVTCouldNotFindVideoDecoderErr,
    kVTVideoDecoderBadDataErr,
    kVTVideoDecoderUnsupportedDataFormatErr,
    kVTVideoDecoderMalfunctionErr,
).map { it.toLong() }

/** AVPlayer leaves out some tracks that it doesn't support. */
internal data class PlayerTrack(
    val mediaType: String?,
    val isPlaying: Boolean,
)

/** Whether [tracks] contain everything that has to be seen and heard. */
internal fun PlaybackSource.canPlay(tracks: List<PlayerTrack>): Boolean {
    val video = tracks.filter { it.mediaType == AVMediaTypeVideo }
    val audio = tracks.filter { it.mediaType == AVMediaTypeAudio }
    val position = audioTrack.takeIf { method == PlaybackMethod.DIRECT }
    val expectedAudio = if (position == null) audio else listOfNotNull(audio.getOrNull(position))
    return (!hasVideo || video.any { it.isPlaying }) && (!hasAudio || expectedAudio.any { it.isPlaying })
}

/** The indices of the audio [tracks] that AVPlayer would mix with the chosen one. */
internal fun PlaybackSource.findExtraAudio(tracks: List<PlayerTrack>): List<Int> {
    if (method != PlaybackMethod.DIRECT || audioTrack == null) return emptyList()
    val audio = tracks.indices.filter { tracks[it].mediaType == AVMediaTypeAudio }
    return audio.filterIndexed { position, index -> position != audioTrack && tracks[index].isPlaying }
}

/** Whether the format is the problem, and not the connection that may be behind it. */
internal fun NSError.isUnplayable(): Boolean {
    val errors = generateSequence(this) { it.userInfo[NSUnderlyingErrorKey] as? NSError }
    return errors.none { it.domain == NSURLErrorDomain } &&
        errors.any {
            (it.domain == AVFoundationErrorDomain && it.code in FORMAT_ERRORS) ||
                (it.domain == NSOSStatusErrorDomain && it.code in DECODER_ERRORS)
        }
}
