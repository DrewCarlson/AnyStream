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

/** Without another [VideoTarget], encoders write H.264 with 8 bits, which every player supports. */
enum class VideoEncoder(
    /** The name for H.264. */
    val codec: String,
    /** How many frames the decoding time is ahead of the picture, because of b-frames. */
    internal val reorderedFrames: Int = 0,
) {
    NVENC("h264_nvenc"),
    QUICK_SYNC("h264_qsv"),
    VAAPI("h264_vaapi"),
    AMF("h264_amf"),
    VIDEO_TOOLBOX("h264_videotoolbox"),

    /** Rockchip, only in the FFmpeg of Jellyfin. */
    ROCKCHIP("h264_rkmpp"),
    VULKAN("h264_vulkan"),

    /** Small boards like the Raspberry Pi 4. */
    V4L2("h264_v4l2m2m"),
    SOFTWARE("libx264", reorderedFrames = 2),
    ;

    val isHardware: Boolean get() = this != SOFTWARE

    /** The name that ffmpeg has for encoding to [target], which only hardware does for others than H.264. */
    fun codecFor(target: VideoTarget): String = if (target == VideoTarget.H264) codec else codec.replaceBefore('_', target.codec)

    /** The last filter, moving the picture from the memory to where the encoder expects it. */
    val inputFilter: String
        get() = when (this) {
            VAAPI, VULKAN -> "format=nv12,hwupload"
            QUICK_SYNC, AMF, ROCKCHIP -> "format=nv12"
            else -> "format=yuv420p"
        }

    internal fun inputFilter(target: VideoTarget): String =
        when {
            target.bitDepth <= 8 -> inputFilter
            this == VAAPI || this == VULKAN -> "format=p010le,hwupload"
            else -> "format=p010le"
        }

    /**
     * Segments are cut on forced keyframes, so none are added by the encoder and
     * the forced ones have to be IDR frames.
     */
    fun arguments(
        maxBitrate: Int,
        target: VideoTarget = VideoTarget.H264,
    ): List<String> {
        val limit = listOf("-maxrate", "$maxBitrate", "-bufsize", "${maxBitrate * 2L}")
        val average = listOf("-b:v", "${maxBitrate * 3L / 4}")
        val quality = listOf("-cq", nvencQuality(target))
        // Playlists promise the main tier. Quick Sync and Rockchip have to be told, the others use it by themselves.
        val tier = if (target.codec == "hevc") listOf("-tier", "main") else emptyList()
        val options = when (this) {
            NVENC -> listOf("-preset", "p4", "-rc", "vbr") + quality + listOf("-b:v", "0", "-forced-idr", "1", "-no-scenecut", "1")

            QUICK_SYNC -> listOf("-preset", "veryfast", "-forced_idr", "1") + tier + average

            VAAPI -> listOf("-rc_mode", "VBR") + average

            AMF -> listOf("-quality", "speed", "-rc", "vbr_peak", "-forced_idr", "1") + average

            // Vulkan chooses the best mode that the driver has, asking for a missing one fails.
            VIDEO_TOOLBOX, VULKAN, V4L2 -> average

            ROCKCHIP -> listOf("-rc_mode", "VBR") + tier + average

            SOFTWARE -> listOf("-preset", "veryfast", "-crf", "21", "-sc_threshold", "0")
        }
        val format = when (target) {
            // Some reorder pictures by themselves, which nothing here needs. Video4Linux only knows the number of the profile.
            VideoTarget.H264 -> {
                val reorders = this == QUICK_SYNC || this == VAAPI || this == AMF || this == VULKAN
                listOf("-profile:v", if (this == V4L2) "77" else "main") + if (reorders) listOf("-bf", "0") else emptyList()
            }

            // Segments have to start with their first picture, reordered ones could be shown before it.
            VideoTarget.HEVC -> {
                listOf("-profile:v", "main", "-tag:v", "hvc1", "-bf", "0")
            }

            VideoTarget.HEVC_HDR10 -> {
                listOf("-profile:v", "main10", "-tag:v", "hvc1", "-bf", "0")
            }

            // Not every encoder has a name for its only profile.
            VideoTarget.AV1 -> {
                listOf("-bf", "0")
            }
        }
        return listOf("-c:v", codecFor(target)) + format + listOf("-g", "9999") + options + limit
    }

    /** The scales of the codecs differ, these look about the same. */
    private fun nvencQuality(target: VideoTarget): String =
        when (target) {
            VideoTarget.H264 -> "21"
            VideoTarget.HEVC, VideoTarget.HEVC_HDR10 -> "24"
            VideoTarget.AV1 -> "30"
        }
}
