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

import anystream.models.DynamicRange
import anystream.service.stream.MediaInfo
import java.nio.file.Path

/** Encoders write H.264 with 8 bits, which every player supports. */
enum class VideoEncoder(
    val codec: String,
    /** How many frames the decoding time is ahead of the picture, because of b-frames. */
    internal val reorderedFrames: Int = 0,
) {
    NVENC("h264_nvenc"),
    QUICK_SYNC("h264_qsv"),
    VAAPI("h264_vaapi"),
    AMF("h264_amf"),
    VIDEO_TOOLBOX("h264_videotoolbox"),
    SOFTWARE("libx264", reorderedFrames = 2),
    ;

    val isHardware: Boolean get() = this != SOFTWARE

    /** Has to be set before the input. */
    internal fun globalArguments(vaapiDevice: Path?): List<String> =
        if (this == VAAPI && vaapiDevice != null) listOf("-vaapi_device", vaapiDevice.toString()) else emptyList()

    /**
     * Options for decoding [video] on the same hardware, empty where that isn't known to help. The picture
     * is copied back, as the filters run in software, which only pays off for video that is hard to decode.
     * ffmpeg decodes in software by itself when the hardware doesn't support a file.
     */
    internal fun decoderArguments(video: MediaInfo.VideoTrack): List<String> {
        val isLarge = (video.width ?: 0) * (video.height ?: 0) > 1920 * 1088
        val isProven = video.codec == "hevc" && video.dynamicRange != DynamicRange.DOLBY_VISION
        return if (this == VIDEO_TOOLBOX && isLarge && isProven) listOf("-hwaccel", "videotoolbox") else emptyList()
    }

    /** The last filter, moving the picture to where the encoder expects it. */
    val inputFilter: String
        get() = when (this) {
            VAAPI -> "format=nv12,hwupload"
            QUICK_SYNC, AMF -> "format=nv12"
            else -> "format=yuv420p"
        }

    /**
     * Segments are cut on forced keyframes, so none are added by the encoder and
     * the forced ones have to be IDR frames.
     */
    fun arguments(maxBitrate: Int): List<String> {
        val limit = listOf("-maxrate", "$maxBitrate", "-bufsize", "${maxBitrate * 2L}")
        val average = listOf("-b:v", "${maxBitrate * 3L / 4}")
        val options = when (this) {
            NVENC -> listOf("-preset", "p4", "-rc", "vbr", "-cq", "21", "-b:v", "0", "-forced-idr", "1", "-no-scenecut", "1")
            QUICK_SYNC -> listOf("-preset", "veryfast", "-forced_idr", "1") + average
            VAAPI -> listOf("-rc_mode", "VBR") + average
            AMF -> listOf("-quality", "speed", "-rc", "vbr_peak", "-forced_idr", "1") + average
            VIDEO_TOOLBOX -> average
            SOFTWARE -> listOf("-preset", "veryfast", "-crf", "21", "-sc_threshold", "0")
        }
        return listOf("-c:v", codec, "-profile:v", "main", "-g", "9999") + options + limit
    }
}
