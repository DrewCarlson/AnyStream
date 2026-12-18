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

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.ui.graphics.vector.ImageVector
import anystream.models.MediaKind

/** What stands for a library. */
internal val MediaKind.icon: ImageVector
    get() = when (this) {
        MediaKind.MOVIE -> Icons.Rounded.Movie
        MediaKind.TV -> Icons.Rounded.Tv
        MediaKind.MUSIC -> Icons.Rounded.MusicNote
        MediaKind.AUDIOBOOK -> Icons.Rounded.Headphones
        MediaKind.BOOK -> Icons.AutoMirrored.Rounded.MenuBook
        else -> Icons.Rounded.VideoLibrary
    }
