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
package anystream.acquisition.migration

import anystream.acquisition.importing.previewFileNames
import anystream.models.ColonStyle
import anystream.models.MediaKind
import anystream.models.api.FileNamePatterns
import kotlinx.serialization.Serializable

/** How the program names its files. */
@Serializable
class RadarrNames(
    val renameMovies: Boolean = false,
    val standardMovieFormat: String,
    val movieFolderFormat: String,
    val colonReplacementFormat: String? = null,
)

fun RadarrNames.toPatterns(): FileNamePatterns =
    FileNamePatterns(
        titleFolder = movieFolderFormat,
        file = standardMovieFormat,
        colonStyle = when (colonReplacementFormat?.lowercase()) {
            "delete" -> ColonStyle.DELETE
            "dash" -> ColonStyle.DASH
            "spacedash" -> ColonStyle.SPACE_DASH
            "spacedashspace" -> ColonStyle.SPACE_DASH_SPACE
            else -> ColonStyle.SMART
        },
    )

/** Whether the server can name movies like that, and find them again. */
fun FileNamePatterns.areUsableForMovies(): Boolean = previewFileNames(this, MediaKind.MOVIE, titles = emptyList()).issues.isEmpty()
