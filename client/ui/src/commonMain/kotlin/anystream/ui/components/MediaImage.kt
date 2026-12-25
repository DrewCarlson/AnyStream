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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Motion
import anystream.ui.theme.colors
import anystream.ui.util.prefersReducedMotion
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade

internal val SecondaryLabelColor = colors.onSurfaceVariant

/**
 * The first of [urls] that can be loaded, or [title] when there is none. It can be empty where the title is next to it. Pictures are only
 * decoded as large as they are shown.
 */
@Composable
internal fun MediaImage(
    urls: List<String>,
    title: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    val fadeMillis = if (prefersReducedMotion()) 0 else Motion.STANDARD
    var index by remember(urls) { mutableIntStateOf(0) }
    Box(
        modifier = modifier.background(colors.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val url = urls.getOrNull(index)
        if (url == null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = SecondaryLabelColor,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 28.dp),
            )
        } else {
            key(url) {
                AsyncImage(
                    model = remember(context, url, fadeMillis) {
                        ImageRequest
                            .Builder(context)
                            .data(url)
                            .crossfade(fadeMillis)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { index += 1 },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
