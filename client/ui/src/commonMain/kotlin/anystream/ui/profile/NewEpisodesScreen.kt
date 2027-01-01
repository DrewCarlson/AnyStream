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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import anystream.models.MetadataId
import anystream.models.api.NewEpisode
import anystream.presentation.calendar.toCalendarDays
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.newepisodes.details
import anystream.presentation.newepisodes.groupByDay
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.ScreenHeader
import anystream.ui.settings.SettingsHeading
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.atStartOfDayIn

private const val FOLLOW_LABEL = "Follow shows you watch"

@Composable
internal fun NewEpisodesScreen(
    model: NewEpisodesScreenModel,
    today: LocalDate,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = "New episodes", onBackClick = onBackClick, modifier = Modifier.listWidth()) {
            OverflowMenu(listOf(MenuGroup(model.followAction)), isFilled = false)
        }
        NewEpisodesList(model, today, onMediaClick)
    }
}

/** Null until the choice is known. */
internal val NewEpisodesScreenModel.followAction: MenuAction?
    get() = episodes?.let {
        MenuAction(
            label = FOLLOW_LABEL,
            isSelected = followsWatched,
            detail = "You can also follow shows from their pages",
            onClick = { onSetFollowsWatched(!followsWatched) },
        )
    }

/** What has arrived, with what airs next below it. */
@Composable
internal fun NewEpisodesList(
    model: NewEpisodesScreenModel,
    today: LocalDate,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val episodes = model.episodes
    val failure = model.failure
    Column(modifier.fillMaxSize()) {
        when {
            episodes != null -> {
                if (failure != null) SettingsMessage(failure, Modifier.listWidth(), isError = true)
                if (model.hasFailedToChange) SettingsMessage("Couldn't save your choice.", Modifier.listWidth(), isError = true)
                EpisodeList(model, episodes, today, onMediaClick)
            }

            failure != null -> {
                ErrorState(failure, model.onRetry)
            }

            else -> {
                LoadingList()
            }
        }
    }
}

@Composable
private fun EpisodeList(
    model: NewEpisodesScreenModel,
    episodes: List<NewEpisode>,
    today: LocalDate,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val days = remember(episodes, today) {
        val zone = TimeZoneContext.System.currentTimeZone()
        episodes.groupByDay(today.atStartOfDayIn(zone), zone)
    }
    val upcomingDays = remember(model.upcoming, today) { model.upcoming.toCalendarDays(today) }
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        if (episodes.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    message = "New episodes of shows you follow appear here.",
                    icon = Icons.Rounded.Notifications,
                    actionLabel = FOLLOW_LABEL,
                    onAction = { model.onSetFollowsWatched(true) }.takeIf { !model.followsWatched },
                )
            }
        }
        days.forEach { (day, dayEpisodes) ->
            item(key = day, contentType = "day") { SettingsHeading(day, Modifier.listWidth()) }
            items(dayEpisodes, key = { it.metadataId.value }, contentType = { "episode" }) { episode ->
                ShowEpisodeRow(
                    showId = episode.showId,
                    showTitle = episode.showTitle,
                    details = episode.details,
                    onClick = { onMediaClick(episode.metadataId) },
                    isFirst = episode === episodes.first(),
                    isNew = episode.isNew,
                )
            }
        }
        upcomingEpisodes(upcomingDays, onMediaClick)
    }
}
