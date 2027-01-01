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

import anystream.models.*
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Poko
@Serializable
class SeasonResponse(
    val show: TvShow,
    val season: TvSeason,
    val episodes: List<Episode> = emptyList(),
    val mediaLinkMap: Map<MetadataId, MediaLink> = emptyMap(),
    override val streamEncodings: Map<MediaLinkId, List<StreamEncoding>> = emptyMap(),
    override val genres: List<Genre> = emptyList(),
    override val cast: List<CastCredit> = emptyList(),
    override val crew: List<CrewCredit> = emptyList(),
    override val companies: List<ProductionCompany> = emptyList(),
    /** The position of the episode played last. */
    val playbackState: PlaybackState? = null,
    val playbackStates: List<PlaybackState> = emptyList(),
    val watchedEpisodeIds: Set<MetadataId> = emptySet(),
    val upNext: UpNext? = null,
    /** Of the user who asked, for every title in this response. Empty for older servers. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
    /** Has to be shown with the episodes when the show isn't in its default order. */
    val orderSources: List<EpisodeOrderSource> = emptyList(),
    /** What is downloaded for the episodes at the moment, empty for older servers. */
    val acquisitions: Map<MetadataId, TitleAcquisition> = emptyMap(),
    /** Null when its show isn't wanted, and for older servers. */
    val wanted: SeasonWanted? = null,
    /** Where the files of its show are, null without any and for older servers. */
    val libraryId: LibraryId? = null,
) : MediaLookupResponse {
    override val title: String = season.name

    override val mediaLinks: List<MediaLink> = mediaLinkMap.values.toList()
}
