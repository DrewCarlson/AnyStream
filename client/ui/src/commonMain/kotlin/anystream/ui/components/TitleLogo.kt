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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.isShortWindow
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.windowSize
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Size

/** Logos are wide or tall, so all of them get the same room. */
private val logoSize: DpSize
    @Composable get() = when {
        LocalKeyFocus.current.isTelevision -> DpSize(300.dp, 80.dp)
        isShortWindow -> DpSize(200.dp, 44.dp)
        windowSize == WindowSize.COMPACT -> DpSize(260.dp, 80.dp)
        else -> DpSize(360.dp, 104.dp)
    }

/** How much a [TitleLogo] takes above the written title, with the distance between them. */
internal val logoRoom: Dp
    @Composable get() = logoSize.height + Space.xs

/** How large a title is below its logo, which says the same. */
private const val TITLE_SCALE = 0.6f

/** For the title below a [TitleLogo], of the style that it has without one. */
internal fun TextStyle.belowLogo(): TextStyle = copy(fontSize = fontSize * TITLE_SCALE, lineHeight = lineHeight * TITLE_SCALE)

/** Above the written title. Its room stays empty until it's loaded, and when that fails. */
@Composable
internal fun TitleLogo(
    id: MetadataId,
    modifier: Modifier = Modifier,
) {
    val size = logoSize
    PlainLogo(
        id,
        modifier
            .height(logoRoom)
            .padding(bottom = Space.xs)
            .widthIn(max = size.width)
            .fillMaxWidth(),
    )
}

/** In the room of the [modifier]. */
@Composable
internal fun PlainLogo(
    id: MetadataId,
    modifier: Modifier = Modifier,
) {
    val url = LocalImageProvider.current.url("logo", id, LOGO_WIDTH)
    key(url) {
        val painter = rememberLogo(url)
        val state by painter.state.collectAsState()
        Logo(painter, state, modifier)
    }
}

@Composable
private fun rememberLogo(url: String?): AsyncImagePainter {
    val context = LocalPlatformContext.current
    // It would only be loaded once its size is known otherwise.
    return rememberAsyncImagePainter(
        remember(context, url) {
            ImageRequest
                .Builder(context)
                .data(url)
                .size(Size.ORIGINAL)
                .build()
        },
    )
}

@Composable
private fun Logo(
    painter: AsyncImagePainter,
    state: AsyncImagePainter.State,
    modifier: Modifier = Modifier,
) {
    val fade = if (prefersReducedMotion()) snap<Float>() else tween(Motion.STANDARD)
    val alpha by animateFloatAsState(if (state is AsyncImagePainter.State.Success) 1f else 0f, fade)
    Box(modifier.graphicsLayer { this.alpha = alpha }) {
        // Keeps it apart from a bright part of the picture behind it.
        listOf(0.5.dp, 1.5.dp).forEach { offset ->
            LogoImage(painter, Modifier.offset(offset, offset), ColorFilter.tint(Color.Black.copy(alpha = 0.3f)))
        }
        LogoImage(painter)
    }
}

@Composable
private fun LogoImage(
    painter: AsyncImagePainter,
    modifier: Modifier = Modifier,
    colorFilter: ColorFilter? = null,
) = Image(
    painter = painter,
    contentDescription = null,
    modifier = modifier.fillMaxSize(),
    alignment = Alignment.BottomStart,
    contentScale = ContentScale.Fit,
    colorFilter = colorFilter,
)

private const val LOGO_WIDTH = 640
