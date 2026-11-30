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
package anystream.ui.collection

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MediaCollection
import anystream.models.MetadataId
import anystream.presentation.collection.sizeLabel
import anystream.ui.components.MediaImage
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusHighlight

private val cardShape = RoundedCornerShape(6.dp)

private const val POSTER_COUNT = 3

/** With an unspecified [width] it is as wide as the parent allows. */
@Composable
internal fun CollectionCard(
    collection: MediaCollection,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dp.Unspecified,
    isFirst: Boolean = false,
) {
    Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .focusHighlight(isFirst)
                .clip(cardShape)
                .clickable(
                    interactionSource = null,
                    indication = ripple(focusRingShape = cardShape),
                    onClickLabel = "Open collection",
                    role = Role.Button,
                    onClick = onClick,
                ).semantics { contentDescription = "${collection.name}, ${collection.sizeLabel}" },
        ) { CollectionPosters(collection.posterIds) }
        Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = collection.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = collection.sizeLabel,
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryLabelColor,
                maxLines = 1,
            )
        }
    }
}

/** The posters of the first titles next to each other, with empty places so that all collections have the same size. */
@Composable
internal fun CollectionPosters(
    posterIds: List<MetadataId>,
    modifier: Modifier = Modifier,
) {
    val images = LocalImageProvider.current
    Box(modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(cardShape), contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(POSTER_COUNT) { index ->
                val id = posterIds.getOrNull(index)
                MediaImage(
                    urls = remember(id) { listOfNotNull(id?.let { images.url("poster", it, 300) }) },
                    title = "",
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
        if (posterIds.isEmpty()) Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = SecondaryLabelColor)
    }
}
