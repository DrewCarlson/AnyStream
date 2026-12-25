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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusHighlight
import anystream.ui.util.windowSize

/** Of a [CoverCard] in a grid. Its cover is wide, so it needs more room than a poster on phones. */
internal val minCoverCardWidth: Dp
    @Composable get() = windowSize.posterWidth.coerceAtLeast(150.dp)

/**
 * A playlist or collection. With an unspecified [width] it is as wide as the parent allows.
 *
 * @param onClickLabel what a click does, for screen readers.
 * @param emptyIcon the cover of an empty one.
 */
@Composable
internal fun CoverCard(
    title: String,
    subtitle: String,
    posterIds: List<MetadataId>,
    onClick: () -> Unit,
    onClickLabel: String,
    modifier: Modifier = Modifier,
    width: Dp = Dp.Unspecified,
    isFirst: Boolean = false,
    emptyIcon: ImageVector = Icons.Rounded.VideoLibrary,
) {
    val interactions = remember { MutableInteractionSource() }
    Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .focusHighlight(isFirst)
                .pressScale(interactions, Corners.small)
                .clickable(
                    interactionSource = interactions,
                    indication = ripple(focusRingShape = Corners.small),
                    onClickLabel = onClickLabel,
                    role = Role.Button,
                    onClick = onClick,
                ).semantics { contentDescription = "$title, $subtitle" },
        ) { PosterCover(posterIds, emptyIcon = emptyIcon) }
        Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
