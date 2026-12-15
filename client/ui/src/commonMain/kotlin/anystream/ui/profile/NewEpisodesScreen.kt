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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.NewEpisode
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.newepisodes.details
import anystream.presentation.newepisodes.groupByAirDate
import anystream.presentation.newepisodes.groupByDay
import anystream.ui.components.MediaImage
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.settings.SettingsHeading
import anystream.ui.settings.ToggleRow
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import kotlin.time.Clock

@Composable
internal fun NewEpisodesScreen(
    model: NewEpisodesScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val episodes = model.episodes
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = "New episodes", onBackClick = onBackClick, modifier = Modifier.listWidth())
        val failure = model.failure
        when {
            episodes != null -> {
                if (failure != null) Message(failure, isError = true, modifier = Modifier.listWidth())
                if (model.hasFailedToChange) Message("The setting couldn't be changed.", isError = true, modifier = Modifier.listWidth())
                EpisodeList(model, episodes, onMediaClick)
            }

            failure != null -> {
                StatusScreen(message = failure, onRetry = model.onRetry)
            }

            else -> {
                StatusScreen()
            }
        }
    }
}

@Composable
private fun EpisodeList(
    model: NewEpisodesScreenModel,
    episodes: List<NewEpisode>,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val days = remember(episodes) { episodes.groupByDay(Clock.System.now()) }
    val upcomingDays = remember(model.upcoming) { model.upcoming.groupByAirDate(Clock.System.now()) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight()),
    ) {
        item(key = "follows") {
            ToggleRow(
                label = "Follow shows that I watch",
                description = "You can follow or leave each show on its page.",
                isChecked = model.followsWatched,
                isEnabled = true,
                onCheckedChange = model.onSetFollowsWatched,
                modifier = Modifier.listWidth(),
            )
        }
        if (episodes.isEmpty()) {
            item(key = "empty") {
                Message("Episodes of the shows you follow appear here when they arrive.", modifier = Modifier.listWidth())
            }
        }
        days.forEach { (day, dayEpisodes) ->
            item(key = day, contentType = "day") { SettingsHeading(day, Modifier.listWidth()) }
            items(dayEpisodes, key = { it.metadataId.value }, contentType = { "episode" }) { episode ->
                NewEpisodeRow(
                    episode = episode,
                    onClick = { onMediaClick(episode.metadataId) },
                    isFirst = episode === episodes.first(),
                )
            }
        }
        upcomingEpisodes(upcomingDays, onMediaClick)
    }
}

@Composable
private fun NewEpisodeRow(
    episode: NewEpisode,
    onClick: () -> Unit,
    isFirst: Boolean,
) {
    Row(
        modifier = Modifier
            .listWidth()
            .padding(horizontal = 8.dp)
            .keepsFocus(isFirst)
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
        if (episode.isNew) {
            Text("New", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}
