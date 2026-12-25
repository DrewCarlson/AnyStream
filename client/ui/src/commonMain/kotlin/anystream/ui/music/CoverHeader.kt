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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.ui.components.MediaImage
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.media.contentWidth
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.WindowSize
import anystream.ui.util.focusHighlight
import anystream.ui.util.isShortWindow
import anystream.ui.util.keepsFocus
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize

/**
 * The top of the page of an album or a book. On phones everything is centered below a large cover, otherwise it is next to it.
 *
 * @param coverRatio the width of the cover compared to its height.
 * @param details what is below the title, its texts have to use the alignment.
 */
@Composable
internal fun CoverHeader(
    coverId: MetadataId?,
    title: String,
    modifier: Modifier = Modifier,
    coverRatio: Float = 1f,
    emptyIcon: ImageVector? = null,
    details: @Composable ColumnScope.(TextAlign) -> Unit,
) {
    val images = LocalImageProvider.current
    HeaderLayout(
        coverRatio = coverRatio,
        modifier = modifier,
        cover = { size ->
            if (coverId == null && emptyIcon != null) {
                EmptyCover(emptyIcon, size)
            } else {
                MediaImage(
                    urls = remember(coverId) { listOfNotNull(coverId?.let { images.url("poster", it, 600) }) },
                    title = "",
                    modifier = size.clip(Corners.small),
                )
            }
        },
    ) { textAlign ->
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = textAlign,
            modifier = Modifier.semantics { heading() },
        )
        details(textAlign)
    }
}

@Composable
internal fun EmptyCover(
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.clip(Corners.small).background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxSize(0.3f),
        )
    }
}

// Nothing in it has to be kept when the window changes.
@Suppress("ktlint:compose:content-slot-reused")
@Composable
private fun HeaderLayout(
    coverRatio: Float,
    cover: @Composable (size: Modifier) -> Unit,
    modifier: Modifier = Modifier,
    details: @Composable ColumnScope.(TextAlign) -> Unit,
) {
    val isShort = isShortWindow
    val height = if (isShort) 200.dp else 280.dp
    val size = Modifier.size(height * coverRatio, height)
    val outside = modifier.fillMaxWidth().padding(start = screenMargin, top = Space.xs, end = screenEndMargin, bottom = Space.m)
    if (windowSize == WindowSize.COMPACT && !isShort) {
        Column(outside, Arrangement.spacedBy(Space.l), Alignment.CenterHorizontally) {
            cover(size)
            Column(verticalArrangement = Arrangement.spacedBy(Space.xxs), horizontalAlignment = Alignment.CenterHorizontally) {
                details(TextAlign.Center)
            }
        }
    } else {
        Row(outside, Arrangement.spacedBy(Space.l), Alignment.CenterVertically) {
            cover(size)
            Column(Modifier.weight(1f), Arrangement.spacedBy(Space.xxs)) { details(TextAlign.Start) }
        }
    }
}

/** Opens the page of who made something, or of the series it belongs to. */
@Composable
internal fun HeaderLink(
    text: String,
    onClick: () -> Unit,
    isEnabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        enabled = isEnabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = Space.xxs),
        modifier = Modifier.keepsFocus(),
    ) { Text(text, style = MaterialTheme.typography.titleLarge) }
}

/** The main action of the page, where the focus starts. */
@Composable
internal fun HeaderButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    isEnabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = isEnabled,
        contentPadding = PaddingValues(horizontal = Space.l),
        modifier = Modifier.focusHighlight(isFirst = true).heightIn(min = 48.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Text(label, Modifier.padding(start = Space.xs))
    }
}

/** Has the shape of a page with a [CoverHeader] and a list below it. */
@Composable
internal fun CoverPageSkeleton(coverRatio: Float) {
    Skeleton(Modifier.contentWidth().fillMaxSize()) {
        Column {
            HeaderLayout(coverRatio, cover = { SkeletonBox(it) }) {
                SkeletonBox(Modifier.width(220.dp).height(28.dp))
                SkeletonBox(Modifier.padding(vertical = Space.xs).width(140.dp).height(14.dp))
                SkeletonBox(Modifier.width(120.dp).height(48.dp), Corners.full)
            }
            repeat(SKELETON_ROWS) {
                SkeletonBox(Modifier.fillMaxWidth().padding(horizontal = screenMargin, vertical = Space.s).height(20.dp))
            }
        }
    }
}

private const val SKELETON_ROWS = 6
