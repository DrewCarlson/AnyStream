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

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.util.formatted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** High enough for a finger, the visible bar is much thinner. */
internal val SEEK_BAR_HEIGHT = 48.dp

private val MIN_PREVIEW_WIDTH = 160.dp
private val MAX_PREVIEW_WIDTH = 240.dp

/**
 * Shows [progress] and [buffered], both from 0 to 1. While the user moves the position it is
 * passed to [onScrub], which has to provide it as [scrubbed]. Only the last one is passed to [onSeek].
 *
 * @param duration zero while it is unknown.
 * @param markers the chapters are marked on the bar.
 * @param frameAt the encoded picture to show above the bar for a position, null without pictures.
 */
@Composable
internal fun SeekBar(
    progress: Float,
    buffered: Float,
    scrubbed: Float?,
    onScrub: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    duration: Duration = Duration.ZERO,
    markers: List<MediaMarker> = emptyList(),
    frameAt: ((Duration) -> ByteArray?)? = null,
) {
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnSeek by rememberUpdatedState(onSeek)
    var isFocused by remember { mutableStateOf(false) }
    val shown = (scrubbed ?: progress).coerceIn(0f, 1f)
    val chapters = remember(markers) { markers.filter { it.type == MediaMarkerType.CHAPTER } }
    BoxWithConstraints(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .fillMaxWidth()
            .height(SEEK_BAR_HEIGHT)
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .semantics {
                contentDescription = "Position"
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                if (duration.isPositive()) {
                    stateDescription = "${duration.at(shown).inWholeMinutes} of ${duration.inWholeMinutes} minutes"
                }
                setProgress { target ->
                    onSeek(target.coerceIn(0f, 1f))
                    true
                }
            }.pointerInput(Unit) {
                awaitEachGesture {
                    fun fractionAt(x: Float) = (x / size.width).coerceIn(0f, 1f)

                    val down = awaitFirstDown()
                    down.consume()
                    var target = fractionAt(down.position.x)
                    try {
                        currentOnScrub(target)
                        val isReleased = drag(down.id) { change ->
                            change.consume()
                            target = fractionAt(change.position.x)
                            currentOnScrub(target)
                        }
                        if (isReleased) currentOnSeek(target)
                    } finally {
                        currentOnScrub(null)
                    }
                }
            },
    ) {
        val isActive = isFocused || scrubbed != null
        val barWidth = maxWidth
        val bar = Modifier.height(if (isActive) 6.dp else 4.dp)
        Box(Modifier.clip(Corners.full)) {
            Spacer(bar.fillMaxWidth().background(Color.White.copy(alpha = 0.25f)))
            Spacer(bar.fillMaxWidth(buffered.coerceIn(0f, 1f)).background(Color.White.copy(alpha = 0.35f)))
            Spacer(bar.fillMaxWidth(shown).background(colors.primary))
            if (duration.isPositive()) {
                chapters.forEach { chapter ->
                    val start = (chapter.start / duration).toFloat()
                    if (start > 0f && start < 1f) {
                        Spacer(bar.offset(x = barWidth * start - 1.dp).width(3.dp).background(colors.background))
                    }
                }
            }
        }
        val handleSize = if (isActive) 18.dp else 14.dp
        if (isFocused) Handle(barWidth * shown, 32.dp, Color.White.copy(alpha = 0.35f))
        Handle(barWidth * shown, handleSize, Color.White)
        if (scrubbed != null && duration.isPositive()) {
            val position = duration.at(shown)
            val barPixels = constraints.maxWidth
            SeekPreview(
                position = position,
                title = chapters.lastOrNull { it.start <= position && position < it.end }?.title,
                frameAt = frameAt,
                width = barWidth.coerceIn(MIN_PREVIEW_WIDTH, MAX_PREVIEW_WIDTH),
                // It takes no space, so the bar stays where it is.
                modifier = Modifier.align(Alignment.TopStart).layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints())
                    layout(0, 0) {
                        placeable.place(previewStart(shown, barPixels, placeable.width), 4.dp.roundToPx() - placeable.height)
                    }
                },
            )
        }
    }
}

/** @param center the distance of its middle from the start of the bar. */
@Composable
private fun Handle(
    center: Dp,
    size: Dp,
    color: Color,
) {
    Spacer(Modifier.offset(x = center - size / 2).size(size).background(color, CircleShape))
}

/** Rounded, because fractions are often just below the second that was chosen. */
internal fun Duration.at(fraction: Float): Duration = POSITION_UNIT * (this / POSITION_UNIT * fraction).roundToInt()

private val POSITION_UNIT = 10.milliseconds

/** @return where a preview begins that is centered above [fraction] of the bar, but doesn't leave it. */
internal fun previewStart(
    fraction: Float,
    barWidth: Int,
    previewWidth: Int,
): Int = (barWidth * fraction - previewWidth / 2f).toInt().coerceIn(0, (barWidth - previewWidth).coerceAtLeast(0))

@Composable
private fun SeekPreview(
    position: Duration,
    title: String?,
    frameAt: ((Duration) -> ByteArray?)?,
    width: Dp,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        // Screen readers read the position of the bar.
        modifier = modifier.clearAndSetSemantics {}.widthIn(max = width),
    ) {
        frameAt?.let { rememberPicture(position, it) }?.let { picture ->
            Image(
                bitmap = picture,
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .width(width)
                    .clip(Corners.small)
                    .border(2.dp, Color.White.copy(alpha = 0.9f), Corners.small),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .background(colors.background.copy(alpha = 0.9f), Corners.small)
                .padding(horizontal = Space.xs, vertical = 2.dp),
        ) {
            title?.let {
                Text(
                    text = it,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(position.formatted(), color = Color.White, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The last picture stays until the next one is decoded, positions in between are left out. */
@Composable
private fun rememberPicture(
    position: Duration,
    frameAt: (Duration) -> ByteArray?,
): ImageBitmap? {
    val currentPosition by rememberUpdatedState(position)
    val picture by produceState<ImageBitmap?>(null, frameAt) {
        snapshotFlow { currentPosition }
            .map(frameAt)
            .distinctUntilChanged { old, new -> old === new }
            .conflate()
            .collect { frame -> value = frame?.let { decodePicture(it) } }
    }
    return picture
}

internal suspend fun decodePicture(frame: ByteArray): ImageBitmap? =
    withContext(Dispatchers.Default) {
        try {
            frame.decodeToImageBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
