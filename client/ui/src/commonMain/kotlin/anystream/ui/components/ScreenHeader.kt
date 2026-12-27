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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.screenMargin

/** Between the edge of an icon button and its icon, which is what has to be at the margin. */
private val ICON_INSET = Space.s

/**
 * The title of a page. A long one gets smaller before it is cut off.
 *
 * @param onBackClick null for the pages of the tabs.
 * @param subtitle one line below the title, like the number of titles.
 * @param actions at the end, at most three icon buttons.
 */
@Composable
internal fun ScreenHeader(
    title: String,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    margin: Dp = screenMargin,
    endMargin: Dp = screenMargin,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val hasBackButton = onBackClick != null && !LocalKeyFocus.current.isTelevision
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = if (hasBackButton) 0.dp else margin, end = endMargin - ICON_INSET)
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasBackButton) BackButton(onClick = onBackClick)
        Column(Modifier.weight(1f).padding(end = Space.xs)) {
            val style = MaterialTheme.typography.headlineMedium
            Text(
                text = title,
                style = style,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = MaterialTheme.typography.headlineSmall.fontSize,
                    maxFontSize = style.fontSize,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        actions()
    }
}
