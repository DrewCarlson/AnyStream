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
package anystream.presentation.media

import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.SeasonResponse
import anystream.models.asFriendlyString
import kotlin.time.Duration

/** Like "8 hr 12 min · 3 hr left", null unless it is known for every episode that can be played. */
val List<EpisodeModel>.timeLabel: String?
    get() {
        // A file with several episodes is played once for all of them.
        val files = filter { it.mediaLinkId != null }.groupBy(EpisodeModel::mediaLinkId).values
        if (files.isEmpty()) return null
        var total = Duration.ZERO
        var left = Duration.ZERO
        files.forEach { episodes ->
            val runtime = episodes.first().runtime ?: return null
            total += runtime
            if (!episodes.all(EpisodeModel::isWatched)) left += runtime * (1.0 - (episodes.first().progress ?: 0f))
        }
        val leftLabel = left.takeIf { it < total }?.asFriendlyString()?.ifBlank { null }
        return listOfNotNull(total.asFriendlyString().ifBlank { return null }, leftLabel?.let { "$it left" }).joinToString(" · ")
    }

/** See [timeLabel], with [states] that can be newer than the response. */
fun SeasonResponse.timeLabel(states: Map<MetadataId, UserMediaState>): String? = toEpisodeModels(states).timeLabel
