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
package anystream.db

import anystream.models.Metadata
import anystream.models.RemoteId
import anystream.models.RemoteIdExtras

data class EpisodeNumber(
    val season: Int,
    val episode: Int,
)

/**
 * The number of this episode in the default order, which other services and NFO files use. It differs from the shown one when
 * the show has another order. See [ShowOrderDao.findDefaultNumber] for episodes that only a file tells.
 */
val Metadata.defaultNumber: EpisodeNumber? get() = findDefaultNumber(remoteId, parentIndex, index, order = null)

/**
 * The id of the provider always has the default numbers. Episodes without one only have those that are shown.
 *
 * @param order that the show is stored in, null for the default one.
 */
fun findDefaultNumber(
    remoteId: String?,
    season: Int?,
    episode: Int?,
    order: String?,
): EpisodeNumber? {
    if (remoteId == null && order != null) return null
    val extras = remoteId?.let { RemoteId.parse(it) }?.extras as? RemoteIdExtras.TvShowExtras
    val defaultSeason = extras?.seasonNumber
    val defaultEpisode = extras?.episodeNumber
    return when {
        defaultSeason != null && defaultEpisode != null -> EpisodeNumber(defaultSeason, defaultEpisode)
        season != null && episode != null -> EpisodeNumber(season, episode)
        else -> null
    }
}
