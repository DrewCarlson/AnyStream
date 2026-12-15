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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.UpcomingEpisode
import anystream.presentation.newepisodes.details
import anystream.ui.components.MediaImage
import anystream.ui.settings.SettingsHeading
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.listWidth

/** What airs next, below the episodes that have arrived. */
internal fun LazyListScope.upcomingEpisodes(
    days: Map<String, List<UpcomingEpisode>>,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    if (days.isEmpty()) return
    // The keys are different from those of the new episodes, which can have the same days.
    item(key = "upcoming", contentType = "day") { SettingsHeading("Upcoming", Modifier.listWidth().padding(top = 16.dp)) }
    days.forEach { (day, episodes) ->
        item(key = "upcoming-$day", contentType = "upcoming-day") {
            Text(
                text = day,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .listWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { heading() },
            )
        }
        items(episodes, key = { "upcoming-${it.metadataId.value}" }, contentType = { "upcoming" }) { episode ->
            UpcomingEpisodeRow(episode, onClick = { onMediaClick(episode.metadataId) })
        }
    }
}

@Composable
private fun UpcomingEpisodeRow(
    episode: UpcomingEpisode,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .listWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val imageProvider = LocalImageProvider.current
        MediaImage(
            urls = remember(episode.showId) { listOf(imageProvider.url("poster", episode.showId, 300)) },
            title = "",
            modifier = Modifier.size(width = 48.dp, height = 72.dp).clip(RoundedCornerShape(6.dp)),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = episode.showTitle,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = episode.details,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
