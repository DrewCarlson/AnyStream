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
package anystream.ui.profile

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import anystream.models.MetadataId
import anystream.models.api.UpcomingEpisode
import anystream.presentation.newepisodes.details
import anystream.ui.settings.SettingsHeading
import anystream.ui.theme.Space
import anystream.ui.util.listWidth

/** What airs next, below the episodes that have arrived. */
internal fun LazyListScope.upcomingEpisodes(
    days: Map<String, List<UpcomingEpisode>>,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    if (days.isEmpty()) return
    // The keys are different from those of the new episodes, which can have the same days.
    item(key = "upcoming", contentType = "day") { SettingsHeading("Upcoming", Modifier.listWidth().padding(top = Space.m)) }
    days.forEach { (day, episodes) ->
        item(key = "upcoming-$day", contentType = "upcoming-day") {
            Text(
                text = day,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .listWidth()
                    .padding(horizontal = Space.m, vertical = Space.xs)
                    .semantics { heading() },
            )
        }
        items(episodes, key = { "upcoming-${it.metadataId.value}" }, contentType = { "upcoming" }) { episode ->
            ShowEpisodeRow(episode.showId, episode.showTitle, episode.details, onClick = { onMediaClick(episode.metadataId) })
        }
    }
}
