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
import anystream.models.EpisodeStyle
import anystream.models.MediaKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import kotlinx.serialization.Serializable

private const val CUSTOM_COLON = 5

/** How the program names its files. */
@Serializable
class SonarrNames(
    val renameEpisodes: Boolean = false,
    val standardEpisodeFormat: String,
    val dailyEpisodeFormat: String,
    val animeEpisodeFormat: String,
    val seriesFolderFormat: String,
    val seasonFolderFormat: String,
    val specialsFolderFormat: String,
    /** Numbers, unlike in Radarr. */
    val multiEpisodeStyle: Int = 0,
    val colonReplacementFormat: Int = 0,
) {
    /** The server has no counterpart for text that people entered themselves. */
    val hasCustomColon: Boolean get() = colonReplacementFormat == CUSTOM_COLON
}

fun SonarrNames.toPatterns(): FileNamePatterns =
    FileNamePatterns(
        titleFolder = seriesFolderFormat,
        file = standardEpisodeFormat,
        seasonFolder = seasonFolderFormat,
        specialsFolder = specialsFolderFormat,
        dailyFile = dailyEpisodeFormat,
        animeFile = animeEpisodeFormat,
        colonStyle = when (colonReplacementFormat) {
            0 -> ColonStyle.DELETE
            1 -> ColonStyle.DASH
            2 -> ColonStyle.SPACE_DASH
            3 -> ColonStyle.SPACE_DASH_SPACE
            else -> ColonStyle.SMART
        },
        episodeStyle = when (multiEpisodeStyle) {
            0 -> EpisodeStyle.EXTEND
            1 -> EpisodeStyle.DUPLICATE
            2 -> EpisodeStyle.REPEAT
            3 -> EpisodeStyle.SCENE
            4 -> EpisodeStyle.RANGE
            else -> EpisodeStyle.PREFIXED_RANGE
        },
    )

/** The patterns by which the server can't name shows, or not find them again. With one of them, none should be used. */
fun FileNamePatterns.findUnusableForShows(): List<FileNamePatternField> =
    previewFileNames(this, MediaKind.TV, titles = emptyList()).issues.mapNotNull { it.field }.distinct()
