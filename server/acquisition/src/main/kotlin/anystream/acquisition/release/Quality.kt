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
package anystream.acquisition.release

import kotlinx.serialization.Serializable

/*
 * The names of all these values are stored in the database, so they can't change.
 */

/** Everything below 720p is SD. */
enum class Resolution(
    val height: Int,
) {
    P480(480),
    P576(576),
    P720(720),
    P1080(1080),
    P2160(2160),
    ;

    val isSd: Boolean get() = height < 720
}

/** Where the video comes from, the worst first. */
enum class ReleaseSource {
    WORKPRINT,

    /** Filmed in a cinema. */
    CAM,

    /** Filmed in a cinema, with the sound of the projector. */
    TELESYNC,

    /** Copied from a film reel. */
    TELECINE,

    /** Sent to the press or a jury before the release. */
    SCREENER,

    /** A disc for one region, published before the others. */
    REGIONAL,
    TV,
    DVD,
    WEB_RIP,
    WEB_DL,
    BLURAY,
    ;

    /** Not made from what was published. Never accepted unless a profile lists them. */
    val isPreRelease: Boolean get() = this <= SCREENER
}

enum class QualityModifier {
    NONE,

    /** The video of the disc without another compression. */
    REMUX,

    /** A copy of the whole disc with its folders or as an image. */
    DISC,

    /** The unchanged stream of a TV station. */
    RAW,
}

/** Everything that the name doesn't say is null, nothing is guessed. */
@Serializable
data class Quality(
    val resolution: Resolution? = null,
    val source: ReleaseSource? = null,
    val modifier: QualityModifier = QualityModifier.NONE,
)

/** What is stated of the dynamic range. A video can have several, and none means that nothing is said. */
enum class HdrKind {
    HDR10,
    HDR10_PLUS,

    /** Without one of the others, only devices with Dolby Vision show the right colors. */
    DOLBY_VISION,
    HLG,
}

enum class VideoCodec { MPEG2, MPEG4, VC1, H264, H265, VP9, AV1 }

enum class AudioCodec { MP3, AAC, VORBIS, OPUS, AC3, EAC3, DTS, DTS_ES, DTS_HD, DTS_HD_MA, DTS_X, TRUEHD, FLAC, PCM }

@Serializable
data class AudioFormat(
    val codec: AudioCodec? = null,
    /** Like `5.1`. */
    val channels: String? = null,
    val isAtmos: Boolean = false,
)

/** Corrected releases. The number of "real" counts more than the version. */
@Serializable
data class Revision(
    /** 2 for a proper or repack, 3 for the second one, and the number of `v2`. */
    val version: Int = 1,
    /** How often it says REAL. */
    val real: Int = 0,
    /** Corrects a release of the same group, and says nothing about those of others. */
    val isRepack: Boolean = false,
) : Comparable<Revision> {
    override fun compareTo(other: Revision): Int = compareValuesBy(this, other, Revision::real, Revision::version)
}
