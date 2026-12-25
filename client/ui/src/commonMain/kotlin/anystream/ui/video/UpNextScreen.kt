/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import anystream.presentation.media.MediaCardModel
import anystream.presentation.player.NEXT_EPISODE_COUNTDOWN
import anystream.presentation.player.PlayNext
import anystream.presentation.player.STILL_WATCHING
import anystream.ui.components.WatchingCard
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.FocusRings
import anystream.ui.util.FocusedInPlace
import anystream.ui.util.prefersReducedMotion
import kotlin.math.roundToInt

internal const val KEEP_WATCHING = "Keep watching"

private const val PICTURE_RATIO = 16f / 9f
private val PICTURE_SHAPE = Corners.medium

/**
 * What to watch after the credits have started, around the small picture of what is still playing.
 *
 * @param next starts by itself at the end when [startsNext].
 * @param isAsking nothing starts then until the user wants it.
 * @param cards with [next] as the first one.
 * @param takesFocus for keys and remote controls.
 * @param onPlacePicture tells where the picture belongs, it isn't drawn here.
 * @param onKeepWatching shows the picture in its full size again, then nothing starts by itself.
 */
@Composable
internal fun UpNextScreen(
    next: PlayNext?,
    cards: List<MediaCardModel>,
    secondsLeft: Int?,
    startsNext: Boolean,
    isAsking: Boolean,
    isTelevision: Boolean,
    takesFocus: Boolean,
    onPlacePicture: (LayoutCoordinates) -> Unit,
    onKeepWatching: () -> Unit,
    onPlayNext: () -> Unit,
    onPlay: (MediaCardModel) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val firstFocus = remember { FocusRequester() }
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        BoxWithConstraints(
            // Taps next to the buttons do nothing.
            modifier
                .fillMaxSize()
                .fadesIn()
                .pointerInput(Unit) { detectTapGestures {} }
                .initialFocus(firstFocus, isWanted = takesFocus),
        ) {
            val isNarrow = maxWidth < 600.dp
            val isLow = maxHeight < 480.dp
            val pictureWidth = minOf(maxWidth * if (isNarrow) 0.6f else 0.45f, maxHeight * 0.4f * PICTURE_RATIO)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .playerPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical, isTelevision)
                    // Large text needs more than a low window has.
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (isLow) Space.s else Space.m),
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.BottomEnd,
                        modifier = Modifier
                            .width(pictureWidth)
                            .aspectRatio(PICTURE_RATIO)
                            .onGloballyPositioned(onPlacePicture)
                            .then(if (next == null) Modifier.focusRequester(firstFocus) else Modifier)
                            .focusBorder(PICTURE_SHAPE)
                            .clip(PICTURE_SHAPE)
                            .clickable(role = Role.Button, onClick = onKeepWatching)
                            .semantics { contentDescription = KEEP_WATCHING },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fullscreen,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(Space.s)
                                .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                                .padding(6.dp)
                                .size(20.dp),
                        )
                    }
                    if (isNarrow) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        UpNextDetails(
                            next = next,
                            secondsLeft = secondsLeft,
                            startsNext = startsNext,
                            isAsking = isAsking,
                            isSmall = isLow,
                            playFocus = firstFocus,
                            onPlayNext = onPlayNext,
                            modifier = Modifier.weight(1f).padding(start = if (isLow) 0.dp else Space.m),
                        )
                    }
                    PlayerButton(
                        icon = Icons.Rounded.Close,
                        name = CLOSE_PLAYER,
                        onClick = onClose,
                    )
                }
                if (isNarrow) {
                    UpNextDetails(
                        next = next,
                        secondsLeft = secondsLeft,
                        startsNext = startsNext,
                        isAsking = isAsking,
                        isSmall = true,
                        playFocus = firstFocus,
                        onPlayNext = onPlayNext,
                        modifier = Modifier.padding(horizontal = Space.m),
                    )
                }
                if (!isLow && cards.isNotEmpty()) {
                    Text(
                        text = "Continue watching",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(horizontal = Space.m).semantics { heading() },
                    )
                }
                FocusRings(isShown = takesFocus) {
                    FocusedInPlace {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.focusRestorer(),
                        ) {
                            items(cards, key = { it.metadataId.value }) { card ->
                                WatchingCard(
                                    card = card,
                                    onPlayClick = { onPlay(card) },
                                    onMenuClick = null,
                                    width = if (isLow) 170.dp else 240.dp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpNextDetails(
    next: PlayNext?,
    secondsLeft: Int?,
    startsNext: Boolean,
    isAsking: Boolean,
    isSmall: Boolean,
    playFocus: FocusRequester,
    onPlayNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = if (isAsking) STILL_WATCHING else "Up next",
            style = MaterialTheme.typography.labelLarge,
            color = SECONDARY_TEXT,
            modifier = Modifier.semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
        if (next == null) return@Column
        Text(
            text = listOfNotNull(next.card?.title.takeIf { next.kind == "episode" }, next.title).joinToString(" · "),
            style = if (isSmall) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (startsNext && !isAsking) {
            // Screen readers would read every second.
            val announcement = if (secondsLeft == null) "Starts when this ends" else "Starts in $NEXT_EPISODE_COUNTDOWN seconds"
            Text(
                text = if (secondsLeft == null) announcement else "Starts in $secondsLeft ${if (secondsLeft == 1) "second" else "seconds"}",
                style = MaterialTheme.typography.bodyMedium,
                color = SECONDARY_TEXT,
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = announcement
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        Button(onClick = onPlayNext, modifier = Modifier.focusRequester(playFocus).focusBorder(ButtonDefaults.shape)) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.padding(end = Space.xs).size(20.dp),
            )
            Text(if (isAsking) "Continue" else "Play now", color = Color.White)
        }
    }
}

/** Fills everything until it [isSmall], then it moves to [small]. What is inside is never created again. */
@Composable
internal fun Modifier.shrinksTo(
    small: Rect?,
    isSmall: Boolean,
): Modifier {
    val share = animateFloatAsState(
        targetValue = if (isSmall && small != null) 1f else 0f,
        animationSpec = if (prefersReducedMotion()) snap() else Motion.enter(Motion.SCREEN),
    )
    return layout { measurable, constraints ->
        val full = Rect(Offset.Zero, Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()))
        val bounds = lerp(full, small ?: full, share.value)
        val placeable = measurable.measure(Constraints.fixed(bounds.width.roundToInt(), bounds.height.roundToInt()))
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(bounds.left.roundToInt(), bounds.top.roundToInt())
        }
    }
}
