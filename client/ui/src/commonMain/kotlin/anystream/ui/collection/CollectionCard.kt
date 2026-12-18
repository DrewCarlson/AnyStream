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

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import anystream.models.MediaCollection
import anystream.presentation.collection.sizeLabel
import anystream.ui.components.CoverCard

/** With an unspecified [width] it is as wide as the parent allows. */
@Composable
internal fun CollectionCard(
    collection: MediaCollection,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dp.Unspecified,
    isFirst: Boolean = false,
) = CoverCard(
    title = collection.name,
    subtitle = collection.sizeLabel,
    posterIds = collection.posterIds,
    onClick = onClick,
    onClickLabel = "Open collection",
    modifier = modifier,
    width = width,
    isFirst = isFirst,
)
