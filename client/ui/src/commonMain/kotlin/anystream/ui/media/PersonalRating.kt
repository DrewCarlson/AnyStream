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
package anystream.ui.media

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.PersonalRating
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.takesFocus

/** One star for every point, the choice closes it. */
@Composable
internal fun RatingSheet(
    title: String,
    rating: PersonalRating,
    onRate: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    fun choose(value: Int?) {
        onDismiss()
        if (value != rating.value) onRate(value)
    }
    BottomSheet(onDismiss) {
        SheetTitle("Rate $title", rating.value?.let { "Your rating is $it of ${PersonalRating.MAX}." })
        Row(
            modifier = Modifier
                .padding(horizontal = Space.m, vertical = Space.xs)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .selectableGroup(),
        ) {
            val current = rating.value ?: 0
            (1..PersonalRating.MAX).forEach { value ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .takesFocus(value == current.coerceAtLeast(1))
                        .focusShape(CircleShape)
                        .selectable(selected = value == current, role = Role.RadioButton) { choose(value) }
                        .semantics { contentDescription = "$value of ${PersonalRating.MAX}" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (value <= current) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.run { if (value <= current) onSurface else onSurfaceVariant },
                    )
                }
            }
        }
        if (rating.value != null) {
            MenuRow("Remove rating", Icons.Rounded.Close, onClick = { choose(null) })
        }
    }
}
