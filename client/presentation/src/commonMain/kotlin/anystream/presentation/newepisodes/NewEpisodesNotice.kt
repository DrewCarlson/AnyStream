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
package anystream.presentation.newepisodes

import anystream.models.MetadataId
import anystream.models.api.NewEpisode
import kotlin.time.Instant

/** What the system tells the user about one show. */
data class NewEpisodesNotice(
    val showId: MetadataId,
    val title: String,
    val text: String,
    /** The episode, or the show when there are more. */
    val opens: MetadataId,
)

/** @param since when the newest episode arrived that the user was told about. */
fun List<NewEpisode>.toNotices(since: Instant): List<NewEpisodesNotice> =
    filter(NewEpisode::isNew)
        .groupBy(NewEpisode::showId)
        .filterValues { episodes -> episodes.any { it.arrivedAt > since } }
        .map { (showId, episodes) ->
            val single = episodes.singleOrNull()
            NewEpisodesNotice(
                showId = showId,
                title = episodes.first().showTitle,
                text = single?.details ?: "${episodes.size} new episodes",
                opens = single?.metadataId ?: showId,
            )
        }
