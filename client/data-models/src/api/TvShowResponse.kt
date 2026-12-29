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

import anystream.models.AverageRating
import anystream.models.BonusFile
import anystream.models.CastCredit
import anystream.models.CrewCredit
import anystream.models.Genre
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.MediaExtras
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.PlaybackState
import anystream.models.ProductionCompany
import anystream.models.StreamEncoding
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserMediaState
import dev.drewhamilton.poko.Poko
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

@Poko
@Serializable
class TvShowResponse(
    val tvShow: TvShow,
    val seasons: List<TvSeason>,
    override val mediaLinks: List<MediaLink> = emptyList(),
    override val streamEncodings: Map<MediaLinkId, List<StreamEncoding>> = emptyMap(),
    override val genres: List<Genre> = emptyList(),
    override val companies: List<ProductionCompany> = emptyList(),
    override val cast: List<CastCredit> = emptyList(),
    override val crew: List<CrewCredit> = emptyList(),
    val playbackState: PlaybackState? = null,
    val upNext: UpNext? = null,
    /** Of the user who asked, for every title in this response. Empty for older servers. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
    val extras: MediaExtras = MediaExtras(),
    /** Where the files are, null without any and for older servers. */
    val libraryId: LibraryId? = null,
    /** Whether the user who asked wants to watch it, null for older servers. */
    val inWatchlist: Boolean? = null,
    /** Trailers, deleted scenes and the like, which aren't in [mediaLinks]. */
    val bonusFiles: List<BonusFile> = emptyList(),
    /** Of the user who asked, null for older servers. */
    val personalRating: PersonalRating? = null,
    /** What it belongs to, without smart ones. Null for older servers. */
    val collections: List<MediaCollection>? = null,
    /** Whether the user who asked sees its new episodes, null for older servers. */
    val isFollowing: Boolean? = null,
    /** Of the next episode without a file, null when it isn't known. */
    val nextAirDate: LocalDate? = null,
    /** Has to be shown with the seasons when the show isn't in its default order. */
    val orderSources: List<EpisodeOrderSource> = emptyList(),
    /** What is downloaded for it at the moment, null when there is nothing and for older servers. */
    val acquisition: TitleAcquisition? = null,
    /** Null when it isn't wanted, and for older servers. */
    val wanted: ShowWanted? = null,
    /** Whether there is a picture of its name. */
    val hasLogo: Boolean = false,
    /** Of all users, null without any rating and for older servers. */
    val averageRating: AverageRating? = null,
    /** What the user waits for, null when nothing is left and for older servers. */
    val awaited: AwaitedEpisode? = null,
) : MediaLookupResponse {
    override val title: String = tvShow.name
}
