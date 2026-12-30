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
package anystream.models.api

import anystream.models.MetadataId
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * The episodes that a file can be.
 *
 * @property showName What the show is called, going by the names of the file and its folders.
 * @property show Null when it isn't known, the user has to choose it first.
 * @property seasonNumber In the name of the file, which can count differently than the show.
 * @property episodeNumber See [seasonNumber].
 * @property currentIds What the file is matched with, by their [EpisodeOption.remoteId].
 * @property isExtra Whether the file is a trailer or something else that can belong to a show without being one of its episodes.
 * @property suggestedIds Others that the name of the file can mean, the likeliest first.
 */
@Serializable
data class EpisodeOptions(
    val fileName: String,
    val showName: String,
    val show: EpisodeOptionShow? = null,
    val seasons: List<EpisodeOptionSeason> = emptyList(),
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val currentIds: List<String> = emptyList(),
    val suggestedIds: List<String> = emptyList(),
    val isExtra: Boolean = false,
)

/**
 * @property metadataId Null when the show isn't in the library yet.
 * @property posterUrl Only when it isn't in the library.
 */
@Serializable
data class EpisodeOptionShow(
    val remoteId: String,
    val title: String,
    val year: Int? = null,
    val metadataId: MetadataId? = null,
    val posterUrl: String? = null,
)

@Serializable
data class EpisodeOptionSeason(
    val number: Int,
    val name: String,
    val episodes: List<EpisodeOption>,
)

/**
 * @property fileNames Other files that are matched with it.
 * @property metadataId Null when the show isn't in the library yet.
 * @property pictureUrl Only when it isn't in the library.
 */
@Serializable
data class EpisodeOption(
    val remoteId: String,
    val seasonNumber: Int,
    val number: Int,
    val title: String,
    val airDate: Instant? = null,
    val overview: String? = null,
    val fileNames: List<String> = emptyList(),
    val metadataId: MetadataId? = null,
    val pictureUrl: String? = null,
)

/** The episodes in a file, so that a match can be judged. */
@Serializable
data class MatchedEpisodes(
    val showTitle: String,
    val episodes: List<EpisodeOption>,
)
