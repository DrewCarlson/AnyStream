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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin

/**
 * The title above a row or list.
 *
 * @param linkLabel what a click does, for screen readers.
 * @param onClick opens the full list, which a chevron shows. Not on TVs, where it would be in the way between two rows. A card at the
 * end of the row has to lead there.
 */
@Composable
internal fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    linkLabel: String = "Show all",
    onClick: (() -> Unit)? = null,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val link = onClick.takeUnless { isTelevision }
    // The background of a pressed or focused title is a little wider than its text.
    val inset = Space.xs
    Row(modifier.fillMaxWidth().padding(start = screenMargin - inset, end = screenEndMargin - inset)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Space.xxs),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .focusShape(Corners.small)
                .then(if (link == null) Modifier else Modifier.link(linkLabel, link))
                .heightIn(min = if (isTelevision) 36.dp else 48.dp)
                .padding(horizontal = inset),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() },
            )
            if (link != null) {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Modifier.link(
    label: String,
    onClick: () -> Unit,
): Modifier =
    keepsFocus().clickable(
        interactionSource = null,
        indication = ripple(focusRingShape = Corners.small),
        onClickLabel = label,
        role = Role.Button,
        onClick = onClick,
    )
