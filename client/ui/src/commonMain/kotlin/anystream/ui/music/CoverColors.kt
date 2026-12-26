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
package anystream.ui.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import anystream.models.MetadataId
import anystream.ui.theme.colors
import anystream.ui.util.LocalImageProvider
import coil3.Image
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What text needs to be read easily. */
private const val MIN_CONTRAST = 4.5f

private const val HUES = 12

/** Less difference between the channels looks gray. */
private const val MIN_CHROMA = 32

/** How much of the picture a color has to cover to be the one of the player. */
private const val MIN_SHARE = 0.05f

/** Enough to know the colors of a picture. */
private const val SAMPLES = 4_096

/** The size in pixels that a cover is loaded in to find its colors, unless a larger one is in memory. */
private const val SAMPLE_SIZE = 64

/** The texts that are the hardest to read on a background. */
private val texts = listOf(colors.onSurfaceVariant, colors.error)

/** The colors of the player, which come from the cover. Its texts can be read on [background], and so can [accent]. */
@Immutable
internal data class CoverColors(
    val background: Color,
    val accent: Color,
) {
    companion object {
        /** For no cover, or one that isn't loaded yet. */
        val Default = CoverColors(colors.surfaceContainer, colors.primary)
    }
}

/** Keeps the colors of the last cover until those of the next one are known. */
@Composable
internal fun rememberCoverColors(coverId: MetadataId?): CoverColors {
    val context = LocalPlatformContext.current
    val images = LocalImageProvider.current
    val url = remember(images, coverId) { coverId?.let { images.url("poster", it, PLAYER_COVER_WIDTH) } }
    var colors by remember { mutableStateOf(CoverColors.Default) }
    LaunchedEffect(context, url) { colors = url?.let { loadCoverColors(context, it) } ?: CoverColors.Default }
    return colors
}

private suspend fun loadCoverColors(
    context: PlatformContext,
    url: String,
): CoverColors? {
    val request = ImageRequest
        .Builder(context)
        .data(url)
        .size(SAMPLE_SIZE)
        // It would replace the large one that is shown.
        .memoryCachePolicy(CachePolicy.READ_ONLY)
        .build()
    val image = SingletonImageLoader.get(context).execute(request).image ?: return null
    return withContext(Dispatchers.Default) { image.toImageBitmap()?.let { coverColorsOf(it.toPixels()) } }
}

/** Null when it isn't made of pixels. */
internal expect fun Image.toImageBitmap(): ImageBitmap?

private fun ImageBitmap.toPixels(): IntArray = IntArray(width * height).also { readPixels(it) }

/** Pixels with a similar color. */
private class PixelGroup {
    var count = 0
        private set

    /** Colorful pixels count more. */
    var weight = 0L
        private set
    private var red = 0L
    private var green = 0L
    private var blue = 0L

    fun add(
        red: Int,
        green: Int,
        blue: Int,
        weight: Int,
    ) {
        count += 1
        this.weight += weight
        this.red += red * weight
        this.green += green * weight
        this.blue += blue * weight
    }

    fun toColor() = Color((red / weight).toInt(), (green / weight).toInt(), (blue / weight).toInt())
}

/** Takes the most colorful hue of the [pixels], which are ARGB. Covers without one get a gray. */
internal fun coverColorsOf(pixels: IntArray): CoverColors {
    val hues = List(HUES) { PixelGroup() }
    val grays = PixelGroup()
    // An odd step doesn't stay in the same columns.
    val step = maxOf(1, pixels.size / SAMPLES) or 1
    for (index in pixels.indices step step) {
        val pixel = pixels[index]
        if (pixel ushr 24 < 128) continue
        val red = pixel shr 16 and 0xFF
        val green = pixel shr 8 and 0xFF
        val blue = pixel and 0xFF
        val chroma = maxOf(red, green, blue) - minOf(red, green, blue)
        if (chroma < MIN_CHROMA) grays.add(red, green, blue, 1) else hues[hueOf(red, green, blue)].add(red, green, blue, chroma)
    }
    val count = grays.count + hues.sumOf { it.count }
    if (count == 0) return CoverColors.Default
    val vivid = hues.maxBy { it.weight }
    val main = if (vivid.count >= count * MIN_SHARE || grays.count == 0) vivid else grays
    return coverColorsOf(main.toColor())
}

/** @return the part of the color wheel, red is in the middle of the first one. */
private fun hueOf(
    red: Int,
    green: Int,
    blue: Int,
): Int {
    val max = maxOf(red, green, blue)
    val chroma = (max - minOf(red, green, blue)).toFloat()
    val hue = 60 * when (max) {
        red -> (green - blue) / chroma
        green -> 2 + (blue - red) / chroma
        else -> 4 + (red - green) / chroma
    }
    return ((hue + 360 + 180f / HUES) % 360 / (360f / HUES)).toInt().coerceIn(0, HUES - 1)
}

private fun coverColorsOf(color: Color): CoverColors {
    val dark = generateSequence(color) { lerp(it, Color.Black, 0.1f) }
        .first { background -> texts.all { contrast(it, background) >= MIN_CONTRAST } }
    // The player still has to stand out from the screen behind it.
    val background = if (dark.luminance() < colors.surfaceContainer.luminance()) colors.surfaceContainer else dark
    val accent = generateSequence(color) { lerp(it, Color.White, 0.1f) }.first { contrast(it, background) >= MIN_CONTRAST }
    return CoverColors(background, accent)
}

/** From 1 for the same color to 21 for black and white. */
internal fun contrast(
    first: Color,
    second: Color,
): Float {
    val lighter = maxOf(first.luminance(), second.luminance())
    val darker = minOf(first.luminance(), second.luminance())
    return (lighter + 0.05f) / (darker + 0.05f)
}
