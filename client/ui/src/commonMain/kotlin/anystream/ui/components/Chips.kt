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

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Corners
import anystream.ui.theme.Space

/** An active filter, pressing it removes the filter. */
@Composable
internal fun RemovableChip(
    label: String,
    onRemove: () -> Unit,
) {
    ChoiceChip(
        label = label,
        isSelected = false,
        trailingIcon = Icons.Rounded.Close,
        description = "Remove filter $label",
        onClick = onRemove,
    )
}

@Composable
internal fun ChoiceChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    description: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    // The space around the text doesn't grow with it.
    val extra = Space.s * (LocalDensity.current.fontScale - 1).coerceIn(0f, 1f)
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        modifier = modifier,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = extra, vertical = extra / 2)
                    .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description }),
            )
        },
        leadingIcon = icon?.let { { ChipIcon(it) } },
        trailingIcon = trailingIcon?.let { { ChipIcon(it) } },
        shape = Corners.full,
        border = null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = scheme.surfaceContainerHighest,
            labelColor = scheme.onSurface,
            iconColor = scheme.onSurface,
            selectedContainerColor = scheme.onSurface,
            selectedLabelColor = scheme.surface,
            selectedLeadingIconColor = scheme.surface,
            selectedTrailingIconColor = scheme.surface,
        ),
    )
}

@Composable
private fun ChipIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
}
