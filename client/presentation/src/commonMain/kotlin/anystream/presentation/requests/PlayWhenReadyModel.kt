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
package anystream.presentation.requests

import anystream.models.MetadataId
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.TitlePictures

/** Shown on the whole screen until a title can be played. */
data class PlayWhenReadyModel(
    /** Empty until it's known. */
    val title: String = "",
    /** Whose pictures are shown. Null as long as only the metadata provider knows the title. */
    val storedId: MetadataId? = null,
    /** Which one of a show, like "S1 E4 · Low Tide". Null for movies, and until it's known. */
    val episode: String? = null,
    /** Of the metadata provider, until the server has its own. */
    val pictures: TitlePictures = TitlePictures(),
    /** Also why nothing comes anymore. Null at the start, until it's known. */
    val progress: TitleProgress? = null,
    /** Another episode that the user hasn't seen, which is here already. */
    val ready: ReadyEpisode? = null,
) : ScreenModel

data class ReadyEpisode(
    /** Like "Play S1 E3 now". */
    val label: String,
    val onPlay: () -> Unit = {},
)
