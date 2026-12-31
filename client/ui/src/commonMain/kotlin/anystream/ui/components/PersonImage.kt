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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.Person
import anystream.ui.theme.colors
import anystream.ui.util.LocalImageProvider
import coil3.compose.AsyncImage

/** The photo of [person], or their initials until there is one. */
@Composable
internal fun PersonImage(
    person: Person,
    size: Dp,
    modifier: Modifier = Modifier,
    imageType: String = "people",
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.surfaceContainerHighest)
            // The name is always next to it.
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = person.name.initials(),
            style = MaterialTheme.typography.run { if (size < 80.dp) titleLarge else headlineLarge },
            maxLines = 1,
        )
        if (person.hasPicture != false) {
            AsyncImage(
                model = LocalImageProvider.current.url(imageType, person.id, 300),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun String.initials(): String {
    val names = split(' ').filter(String::isNotBlank)
    return listOfNotNull(names.firstOrNull(), names.drop(1).lastOrNull()).joinToString("") { it.take(1).uppercase() }
}
