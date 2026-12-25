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
package anystream.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize

/** Enough for the widest window. */
private const val ROW_CARDS = 12
private const val GRID_CARDS = 40

/** Holds the shapes of what is loading, which fade in and out together. Screen readers only hear that it is loading. */
@Composable
internal fun Skeleton(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val alpha = if (prefersReducedMotion()) {
        null
    } else {
        rememberInfiniteTransition().animateFloat(
            initialValue = 1f,
            targetValue = 0.5f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse),
        )
    }
    Box(
        modifier
            .graphicsLayer { this.alpha = alpha?.value ?: 1f }
            .clearAndSetSemantics { contentDescription = "Loading" },
    ) { content() }
}

/** One shape in a [Skeleton], [modifier] has to give it a size. */
@Composable
internal fun SkeletonBox(
    modifier: Modifier = Modifier,
    shape: Shape = Corners.small,
) = Spacer(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, shape))

/** Several lines of text in a [Skeleton], the last one is shorter. */
@Composable
internal fun SkeletonText(
    modifier: Modifier = Modifier,
    lines: Int = 3,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        repeat(lines) { line -> SkeletonBox(Modifier.fillMaxWidth(if (line == lines - 1) 0.6f else 1f).height(14.dp)) }
    }
}

/** A row of cards with its title in a [Skeleton]. */
@Composable
internal fun SkeletonRow(
    modifier: Modifier = Modifier,
    cardWidth: Dp = windowSize.posterWidth,
    aspectRatio: Float = POSTER_ASPECT_RATIO,
) {
    Column(modifier.fillMaxWidth().padding(start = screenMargin)) {
        Box(Modifier.height(48.dp), contentAlignment = Alignment.CenterStart) { SkeletonBox(Modifier.width(180.dp).height(20.dp)) }
        Row(
            modifier = Modifier.fillMaxWidth().clipToBounds().wrapContentWidth(Alignment.Start, unbounded = true),
            horizontalArrangement = Arrangement.spacedBy(windowSize.cardSpacing),
        ) {
            repeat(ROW_CARDS) { SkeletonCard(Modifier.width(cardWidth), aspectRatio) }
        }
    }
}

/** A grid of cards in a [Skeleton], with the columns of the real one. */
@Composable
internal fun SkeletonGrid(
    modifier: Modifier = Modifier,
    aspectRatio: Float = POSTER_ASPECT_RATIO,
    contentPadding: PaddingValues = gridPadding(),
    minCardWidth: Dp = windowSize.minGridPosterWidth,
) {
    val size = windowSize
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minCardWidth),
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(size.cardSpacing + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
        contentPadding = contentPadding,
        userScrollEnabled = false,
    ) {
        items(GRID_CARDS) { SkeletonCard(aspectRatio = aspectRatio) }
    }
}

@Composable
private fun SkeletonCard(
    modifier: Modifier = Modifier,
    aspectRatio: Float = POSTER_ASPECT_RATIO,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        SkeletonBox(Modifier.fillMaxWidth().aspectRatio(aspectRatio))
        SkeletonBox(Modifier.fillMaxWidth(0.7f).height(14.dp))
        SkeletonBox(Modifier.fillMaxWidth(0.4f).height(10.dp))
    }
}

/** Rows with a picture and two lines of text in a [Skeleton]. */
@Composable
internal fun SkeletonList(
    minColumnWidth: Dp,
    pictureWidth: Dp,
    aspectRatio: Float,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minColumnWidth),
        userScrollEnabled = false,
        horizontalArrangement = Arrangement.spacedBy(windowSize.cardSpacing),
        verticalArrangement = Arrangement.spacedBy(Space.m),
        contentPadding = gridPadding(),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(GRID_CARDS) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                SkeletonBox(Modifier.width(pictureWidth).aspectRatio(aspectRatio))
                SkeletonText(Modifier.weight(1f), lines = 2)
            }
        }
    }
}
