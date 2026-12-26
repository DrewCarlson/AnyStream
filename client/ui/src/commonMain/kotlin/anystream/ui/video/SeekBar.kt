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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.prefersReducedMotion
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
 * They are functions, because they change all the time and only matter for drawing.
 *
 * @param duration zero while it is unknown.
 * @param markers the chapters are marked on the bar.
 * @param frameAt the encoded picture to show above the bar for a position, null without pictures.
 */
@Composable
internal fun SeekBar(
    progress: () -> Float,
    buffered: () -> Float,
    scrubbed: () -> Float?,
    onScrub: (Float?) -> Unit,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    duration: Duration = Duration.ZERO,
    markers: List<MediaMarker> = emptyList(),
    frameAt: ((Duration) -> ByteArray?)? = null,
) {
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentScrubbed by rememberUpdatedState(scrubbed)
    var isFocused by remember { mutableStateOf(false) }
    val isScrubbing by remember { derivedStateOf { currentScrubbed() != null } }
    val shown = { (scrubbed() ?: progress()).coerceIn(0f, 1f) }
    val chapters = remember(markers) { markers.filter { it.type == MediaMarkerType.CHAPTER } }
    val chapterStarts = remember(chapters, duration) {
        if (duration.isPositive()) chapters.map { (it.start / duration).toFloat() }.filter { it > 0f && it < 1f } else emptyList()
    }
    val activity = animateFloatAsState(
        targetValue = if (isFocused || isScrubbing) 1f else 0f,
        animationSpec = if (prefersReducedMotion()) snap() else Motion.enter(Motion.QUICK),
    )
    val played = colors.primary
    val chapterColor = colors.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(SEEK_BAR_HEIGHT)
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .semantics {
                contentDescription = "Position"
                progressBarRangeInfo = ProgressBarRangeInfo(shown(), 0f..1f)
                if (duration.isPositive()) {
                    stateDescription = "${duration.at(shown()).inWholeMinutes} of ${duration.inWholeMinutes} minutes"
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
            }.drawBehind {
                val barHeight = lerp(4.dp, 6.dp, activity.value).toPx()
                val top = (size.height - barHeight) / 2
                val radius = CornerRadius(barHeight / 2)

                fun drawBar(
                    share: Float,
                    color: Color,
                ) = drawRoundRect(color, Offset(0f, top), Size(size.width * share, barHeight), radius)
                drawBar(1f, Color.White.copy(alpha = 0.25f))
                drawBar(buffered().coerceIn(0f, 1f), Color.White.copy(alpha = 0.35f))
                val position = shown()
                drawBar(position, played)
                chapterStarts.forEach { start ->
                    drawRect(chapterColor, Offset(size.width * start - 1.dp.toPx(), top), Size(3.dp.toPx(), barHeight))
                }
                val handle = Offset(size.width * position, center.y)
                if (isFocused) drawCircle(Color.White.copy(alpha = 0.35f), 16.dp.toPx(), handle)
                drawCircle(Color.White, lerp(7.dp, 9.dp, activity.value).toPx(), handle)
            },
    ) {
        if (isScrubbing && duration.isPositive()) {
            ScrubPreview(
                scrubbed = scrubbed,
                duration = duration,
                chapters = chapters,
                frameAt = frameAt,
                modifier = Modifier.align(Alignment.TopStart),
            )
        }
    }
}

/** It takes no space, so the bar stays where it is. */
@Composable
private fun ScrubPreview(
    scrubbed: () -> Float?,
    duration: Duration,
    chapters: List<MediaMarker>,
    frameAt: ((Duration) -> ByteArray?)?,
    modifier: Modifier = Modifier,
) {
    val fraction = (scrubbed() ?: return).coerceIn(0f, 1f)
    val position = duration.at(fraction)
    SeekPreview(
        position = position,
        title = chapters.lastOrNull { it.start <= position && position < it.end }?.title,
        frameAt = frameAt,
        fraction = fraction,
        modifier = modifier,
    )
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

/** The picture and the time are both above [fraction] of the bar as long as each of them fits. */
@Composable
private fun SeekPreview(
    position: Duration,
    title: String?,
    frameAt: ((Duration) -> ByteArray?)?,
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    Layout(
        // Screen readers read the position of the bar.
        modifier = modifier.clearAndSetSemantics {},
        measurePolicy = { measurables, constraints ->
            val barWidth = constraints.maxWidth
            val width = barWidth.coerceIn(MIN_PREVIEW_WIDTH.roundToPx(), MAX_PREVIEW_WIDTH.roundToPx())
            val parts = measurables.map { it.measure(Constraints(maxWidth = width)) }
            layout(0, 0) {
                var bottom = 4.dp.roundToPx()
                parts.asReversed().forEach { part ->
                    part.place(previewStart(fraction, barWidth, part.width), bottom - part.height)
                    bottom -= part.height + 6.dp.roundToPx()
                }
            }
        },
        content = {
            frameAt?.let { rememberPicture(position, it) }?.let { picture ->
                Image(
                    bitmap = picture,
                    contentDescription = null,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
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
        },
    )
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
