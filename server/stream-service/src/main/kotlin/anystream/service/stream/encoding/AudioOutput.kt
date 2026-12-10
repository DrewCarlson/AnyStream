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
package anystream.service.stream.encoding

import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.StreamFormat
import anystream.service.stream.MediaInfo
import anystream.service.stream.playableIn

private const val STEREO = 2
private const val SURROUND = 6

private const val SURROUND_BITRATE = 384_000
private const val STEREO_BITRATE = 192_000
private const val LOW_STEREO_BITRATE = 128_000

/** With less for the whole stream, the video needs it more than the sound. */
private const val MIN_BITRATE_FOR_BETTER_AUDIO = 3_000_000

/** All that follows relies on these channels. Larger layouts are mixed into them, missing channels are silent. */
private const val SURROUND_LAYOUT = "aformat=sample_fmts=fltp:channel_layouts=5.1"

/**
 * Speech is in the center. Usual mixes play it at 0.7 and the front at 1, which hides it behind music and
 * effects. The weights are fixed, unlike those that ffmpeg reads from AC-3 files.
 */
private const val MIX_TO_STEREO = "pan=stereo|FL=FC+0.7*FL+0.5*BL|FR=FC+0.7*FR+0.5*BR"

/** The same for surround sound, with less bass, as walls hardly stop it. */
private const val MIX_FOR_NIGHT = "pan=5.1|FL=0.7*FL|FR=0.7*FR|FC=FC|LFE=0.5*LFE|BL=0.7*BL|BR=0.7*BR"

/** Everything becomes 12 dB louder, except for what is above -26 dB. The loudest channel decides, so the directions stay. */
private const val COMPRESS = "acompressor=threshold=0.05:ratio=4:attack=5:release=400:makeup=4:link=maximum"

/** Mixed channels can exceed the maximum together. Leaves 2 dB, as AAC doesn't keep the peaks exactly. */
private const val LIMIT = "alimiter=limit=0.8:level=disabled"

/** How audio is encoded, always as AAC. */
data class AudioOutput(
    val channels: Int = STEREO,
    val bitrate: Int = STEREO_BITRATE,
    val filters: List<String> = emptyList(),
)

/**
 * Keep surround sound where it can be heard, and speech audible everywhere else.
 *
 * @param maxBitrate the user allows for the whole stream.
 * @param isLastResort whether the player failed before, stereo works everywhere.
 */
internal fun chooseAudioOutput(
    audio: MediaInfo.AudioTrack,
    capabilities: ClientCapabilities,
    mode: AudioMode?,
    maxBitrate: Int?,
    isLastResort: Boolean,
    format: StreamFormat = StreamFormat.HLS,
): AudioOutput {
    val sourceChannels = audio.channels ?: STEREO
    val isLow = maxBitrate != null && maxBitrate < MIN_BITRATE_FOR_BETTER_AUDIO
    val decodesSurround = capabilities
        .playableIn(format)
        .flatMap { it.audio }
        .any { it.codec == "aac" && (it.maxChannels ?: SURROUND) >= SURROUND }
    val hearsSurround = (capabilities.outputChannels ?: STEREO) >= SURROUND && decodesSurround
    val channels = if (sourceChannels > STEREO && hearsSurround && !isLow && !isLastResort) SURROUND else STEREO
    val isNight = mode == AudioMode.NIGHT
    return AudioOutput(
        channels = channels,
        bitrate = when {
            channels == SURROUND -> SURROUND_BITRATE
            isLow -> LOW_STEREO_BITRATE
            else -> STEREO_BITRATE
        },
        filters = listOfNotNull(
            SURROUND_LAYOUT.takeIf { sourceChannels > STEREO },
            when {
                sourceChannels <= STEREO -> null
                channels == STEREO -> MIX_TO_STEREO
                else -> MIX_FOR_NIGHT.takeIf { isNight }
            },
            COMPRESS.takeIf { isNight },
            LIMIT.takeIf { isNight || sourceChannels > channels },
        ),
    )
}
