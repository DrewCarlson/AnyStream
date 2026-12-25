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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.ui.theme.Corners
import anystream.ui.util.LocalImageProvider

private const val MAX_POSTERS = 4

/**
 * The cover of a playlist or collection, made of the posters of its first titles next to each other. A single title fills it with its
 * backdrop, and an empty list with the [emptyIcon].
 */
@Composable
internal fun PosterCover(
    posterIds: List<MetadataId>,
    modifier: Modifier = Modifier,
    emptyIcon: ImageVector = Icons.Rounded.VideoLibrary,
) {
    val images = LocalImageProvider.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(Corners.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        val ids = posterIds.take(MAX_POSTERS)
        val posterWidth = if (ids.size > 2) 180 else 300
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ids.forEach { id ->
                MediaImage(
                    urls = remember(id, ids.size) {
                        listOfNotNull(images.url("backdrop", id, 640).takeIf { ids.size == 1 }, images.url("poster", id, posterWidth))
                    },
                    title = "",
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
        if (ids.isEmpty()) {
            Icon(
                imageVector = emptyIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
        }
    }
}
