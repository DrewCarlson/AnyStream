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

import anystream.models.VideoLimit
import anystream.service.stream.MediaInfo
import anystream.service.stream.encoding.hardware.HardwareOverlay
import anystream.service.stream.scaleFor
import com.github.kokorin.jaffree.ffmpeg.NullOutput
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Subtitles that are shown for longer are missing when the video starts in the middle of them. */
private val SUBTITLE_LEAD = 30.seconds

/** Smaller differences in shape come from cropping a few pixels, and are not worth black bars. */
private const val ASPECT_TOLERANCE = 0.02

/** The sizes of DVDs, which are stretched to 4:3 or 16:9. */
private const val SD_WIDTH = 720
private const val SD_HEIGHT = 576

/** Broadcasts and half D1 discs store fewer columns, which are stretched over the whole screen. */
private val SUBSAMPLED_WIDTHS = setOf(352, 480, 528, 544)
private const val MIN_SUBSAMPLED_PIXEL_ASPECT = 1.1

/**
 * ffmpeg repeats the current picture for every frame of the video, which doubles the cost of an
 * encode. These end right before a millisecond, so all but two per second can be told apart from
 * real changes and dropped. Dropping all of them would stop the video until the next subtitle.
 */
private const val SKIP_REPEATED_PICTURES =
    "select=isnan(prev_selected_t)+gte(t-prev_selected_t\\,0.5)+mod(pts+1\\,1000)"

/** @param canvas the size of the screen that the pictures are positioned on. */
data class ImageSubtitle(
    val streamIndex: Int,
    val canvas: FrameSize,
)

data class FrameSize(
    val width: Int,
    val height: Int,
)

/**
 * The arguments that draw a subtitle into the video. The media file has to be opened a second time
 * with [inputArguments], as its second input, and [reader] is added after all other outputs.
 */
internal class SubtitleOverlay(
    val inputArguments: List<String>,
    /** Replaces the video filters, its output is [VIDEO_LABEL]. */
    val filterComplex: String,
    /**
     * Without another stream that is read from the second input, ffmpeg searches for the next subtitle first.
     * Audio is preferred, as subtitles are late when video frames are stored in another order than they are shown.
     */
    val reader: NullOutput,
    /** Of the encoded video, which can be larger than the original. */
    val size: FrameSize,
) {
    companion object {
        const val VIDEO_LABEL = "video"
    }
}

/**
 * Draw [subtitle] into [video]. Needs `-copyts -start_at_zero` like all other streams.
 *
 * @param videoFilters deinterlace, scale to [encodedSize] and convert the colors.
 * @param encoderFilter moves the result to where the encoder expects it, empty when it is there already.
 * @param readFrom where ffmpeg starts to read the video, which is earlier than the first segment when it is trimmed.
 * @param hardware draws the subtitle where [videoFilters] leave the video, only when nothing has to be added to the sides.
 */
internal fun createSubtitleOverlay(
    video: MediaInfo.VideoTrack,
    audio: MediaInfo.AudioTrack?,
    subtitle: ImageSubtitle,
    videoFilters: List<String>,
    encoderFilter: String,
    limit: VideoLimit?,
    readFrom: Duration,
    hardware: HardwareOverlay? = null,
): SubtitleOverlay {
    val frame = video.encodedSize(limit)
    val screen = screenSize(video, subtitle.canvas, frame)
    val size = video.overlaySize(subtitle, limit)
    val mainFilters = videoFilters +
        listOfNotNull("pad=${screen.width}:${screen.height}:(ow-iw)/2:(oh-ih)/2".takeIf { screen != frame })
    val main = if (mainFilters.isEmpty()) "" else "[0:${video.index}]${mainFilters.joinToString(",")}[main];"
    val source = if (mainFilters.isEmpty()) "[0:${video.index}]" else "[main]"
    val lastFilters = listOfNotNull(
        // Otherwise a subtitle that ends after the video adds a frame.
        hardware?.filter ?: "overlay=repeatlast=0",
        "scale=${size.width}:${size.height}".takeIf { size != screen },
        encoderFilter.ifEmpty { null },
    )
    val subtitleFilters = listOf(SKIP_REPEATED_PICTURES, "scale=${screen.width}:${screen.height}") + hardware?.subtitleFilters.orEmpty()
    return SubtitleOverlay(
        inputArguments = buildList {
            val start = readFrom - SUBTITLE_LEAD
            if (start > ZERO) {
                add("-ss")
                add("%.3f".format(Locale.ROOT, start.toDouble(SECONDS)))
            }
            // ffmpeg drops what doesn't fit into its guess.
            add("-canvas_size")
            add("${subtitle.canvas.width}x${subtitle.canvas.height}")
        },
        filterComplex = main +
            "[1:${subtitle.streamIndex}]${subtitleFilters.joinToString(",")}[subtitles];" +
            "$source[subtitles]${lastFilters.joinToString(",")}[${SubtitleOverlay.VIDEO_LABEL}]",
        reader = NullOutput().addMap(1, (audio?.index ?: video.index).toString()).copyAllCodecs(),
        size = size,
    )
}

/** The size of [this] with [subtitle] drawn into it. */
internal fun MediaInfo.VideoTrack.overlaySize(
    subtitle: ImageSubtitle,
    limit: VideoLimit?,
): FrameSize {
    val screen = screenSize(this, subtitle.canvas, encodedSize(limit))
    return limit?.let(screen::fitInto) ?: screen
}

/** The size of [this] after it was rotated and scaled to fit into [limit]. */
internal fun MediaInfo.VideoTrack.encodedSize(limit: VideoLimit?): FrameSize {
    val scale = limit?.scaleFor(this) ?: 1.0
    val (width, height) = listOf(width ?: SD_WIDTH, height ?: SD_HEIGHT)
        .map { ((if (scale < 1) (it * scale).roundToInt() else it) / 2 * 2).coerceAtLeast(2) }
    return if (rotation % 180 == 0) FrameSize(width, height) else FrameSize(height, width)
}

/**
 * Subtitles are positioned on the screen of the disc, but the black bars around the video were often
 * cropped since. They are added again, as they can contain text.
 */
private fun screenSize(
    video: MediaInfo.VideoTrack,
    canvas: FrameSize,
    frame: FrameSize,
): FrameSize {
    val pixelAspect = if (video.rotation % 180 == 0) video.pixelAspect else 1 / video.pixelAspect
    val videoAspect = frame.width * pixelAspect / frame.height
    val isSdCanvas = canvas.width <= SD_WIDTH && canvas.height <= SD_HEIGHT
    val isSdVideo = (video.width ?: 0) <= SD_WIDTH && (video.height ?: 0) <= SD_HEIGHT
    // With half of the lines too, the pixels are shaped like those of the disc.
    val isSubsampled = video.width in SUBSAMPLED_WIDTHS &&
        (video.height ?: 0) > canvas.height / 2 &&
        video.pixelAspect > MIN_SUBSAMPLED_PIXEL_ASPECT
    val canvasAspect = when {
        !isSdCanvas -> canvas.width / canvas.height.toDouble()

        canvas == FrameSize(video.width ?: 0, video.height ?: 0) -> return frame

        isSdVideo && isSubsampled -> checkNotNull(video.width) * video.pixelAspect / canvas.height

        isSdVideo && video.pixelAspect != 1.0 -> canvas.width * video.pixelAspect / canvas.height

        // A video with square pixels doesn't tell how the disc was stretched.
        videoAspect > 1.5 -> 16 / 9.0

        else -> 4 / 3.0
    }
    val difference = canvasAspect / videoAspect
    return when {
        abs(difference - 1) <= ASPECT_TOLERANCE -> frame
        difference > 1 -> frame.copy(width = (frame.width * difference / 2).roundToInt() * 2)
        else -> frame.copy(height = (frame.height / difference / 2).roundToInt() * 2)
    }
}

private fun FrameSize.fitInto(limit: VideoLimit): FrameSize {
    val scale = min(
        max(limit.width, limit.height) / max(width, height).toDouble(),
        min(limit.width, limit.height) / min(width, height).toDouble(),
    )
    if (scale >= 1) return this
    return FrameSize((width * scale / 2).toInt() * 2, (height * scale / 2).toInt() * 2)
}
