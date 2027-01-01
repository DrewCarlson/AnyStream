/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.models.api

import anystream.models.CastCredit
import anystream.models.CrewCredit
import anystream.models.Episode
import anystream.models.Genre
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.ProductionCompany
import anystream.models.StreamEncoding
import anystream.models.TvShow
import anystream.models.UserMediaState
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Poko
@Serializable
class EpisodeResponse(
    val episode: Episode,
    val show: TvShow,
    override val mediaLinks: List<MediaLink> = emptyList(),
    override val streamEncodings: Map<MediaLinkId, List<StreamEncoding>> = emptyMap(),
    override val cast: List<CastCredit> = emptyList(),
    override val crew: List<CrewCredit> = emptyList(),
    override val genres: List<Genre> = emptyList(),
    override val companies: List<ProductionCompany> = emptyList(),
    val playbackState: PlaybackState? = null,
    val previousEpisode: Episode? = null,
    val nextEpisode: Episode? = null,
    /** The closest ones that have a file, null for older servers. */
    val previousPlayable: UpNext? = null,
    val nextPlayable: UpNext? = null,
    /** All episodes in the file that is played, when there are several. */
    val fileEpisodes: List<Episode> = emptyList(),
    /** Of the user who asked, for every title in this response. Empty for older servers. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
    /**
     * Where the user who asked continues each of the files, which can be the position in another version of the same cut.
     * Null for older servers.
     */
    val filePositions: Map<MediaLinkId, PlaybackState>? = null,
    /** What is downloaded for it at the moment, null when there is nothing and for older servers. */
    val acquisition: TitleAcquisition? = null,
    /** Null when its show isn't wanted, and for older servers. Only with its state and date for users who can't manage downloads. */
    val wanted: WantedStatus? = null,
    /** Where the files of its show are, null without any and for older servers. */
    val libraryId: LibraryId? = null,
) : MediaLookupResponse {
    override val title: String = episode.name

    val otherFileEpisodes: List<Episode>
        get() = fileEpisodes.filter { it.id != episode.id }
}
