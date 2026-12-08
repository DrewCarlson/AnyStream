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
package anystream.models

import kotlinx.serialization.Serializable
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO

/** Which tracks are played equally loud. */
@Serializable
enum class LoudnessMode(
    val label: String,
) {
    OFF("Off"),

    /** All of them. */
    TRACK("Every track"),

    /** Quiet tracks of an album stay quieter than its others. */
    ALBUM("Every album"),
    ;

    /**
     * What the samples of a track have to be multiplied with. Never more than 1, as players can only make them
     * quieter, and less when the loudest one would be cut off otherwise. Without a known [loudness] it plays as it is.
     */
    fun volumeOf(loudness: TrackLoudness?): Float {
        if (loudness == null || this == OFF) return 1f
        val usesAlbum = this == ALBUM && loudness.albumGain != null
        val gain = (if (usesAlbum) loudness.albumGain else loudness.trackGain) ?: return 1f
        val peak = (if (usesAlbum) loudness.albumPeak else loudness.trackPeak) ?: 1.0
        return minOf(10.0.pow(gain / 20), 1 / maxOf(peak, 1.0)).toFloat()
    }
}

/** What is needed to play a track or its album as loud as all others, gains are in dB and a peak of 1 is the maximum. */
@Serializable
data class TrackLoudness(
    /** Null when nothing can be heard. */
    val trackGain: Double? = null,
    /** Null when it isn't known. */
    val trackPeak: Double? = null,
    val albumGain: Double? = null,
    val albumPeak: Double? = null,
)

/** How a user wants to hear music, on all devices. */
@Serializable
data class MusicPreferences(
    val loudness: LoudnessMode = LoudnessMode.TRACK,
    /** How long two tracks are heard together, zero to play one after the other. */
    val crossfade: Duration = ZERO,
)
