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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.Dialog
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.IconButton
import anystream.components.PosterImage
import anystream.components.SectionHeader
import anystream.models.ImageType
import anystream.models.api.NewEpisode
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.newepisodes.details
import anystream.presentation.newepisodes.groupByDay
import anystream.screens.settings.SettingsToggleRow
import anystream.screens.settings.sections.FormMessage
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Clock

private const val TITLE = "New episodes"

/** What arrived of the shows that the user follows. */
@Composable
fun NewEpisodesScreen(model: NewEpisodesScreenModel) {
    val episodes = model.episodes
    val failure = model.failure
    when {
        episodes != null -> EpisodesPage(model, episodes)
        failure != null -> ListPageError(TITLE, failure, onRetry = model.onRetry)
        else -> ListPage(TITLE) { Loading { ListRowsSkeleton() } }
    }
}

@Composable
private fun EpisodesPage(
    model: NewEpisodesScreenModel,
    episodes: List<NewEpisode>,
) {
    var isChoosing by remember { mutableStateOf(false) }
    ListPage(
        title = TITLE,
        actions = { IconButton("bi-gear", "Choose which shows to follow", tooltipPlacement = "bottom") { isChoosing = true } },
    ) {
        if (episodes.isEmpty()) {
            EmptyState("bi-bell", "No new episodes", "Episodes of the shows you follow appear here when they arrive.")
        }
        val days = remember(episodes) { episodes.groupByDay(Clock.System.now()) }
        days.forEach { (day, dayEpisodes) ->
            key(day) {
                SectionHeader(day)
                Ul({ classes("list-unstyled") }) {
                    dayEpisodes.forEach { episode -> key(episode.metadataId) { EpisodeRow(episode) } }
                }
            }
        }
        UpcomingEpisodes(model.upcoming)
        CalendarFeed()
        model.failure?.let { ErrorBar(it, model.onRetry) }
    }
    if (isChoosing) FollowedShowsDialog(model, onClose = { isChoosing = false })
}

@Composable
private fun FollowedShowsDialog(
    model: NewEpisodesScreenModel,
    onClose: () -> Unit,
) {
    Dialog("Followed shows", onClose) {
        SettingsToggleRow(
            label = "Follow shows that I watch",
            description = "You can follow or leave each show on its page.",
            checked = model.followsWatched,
            onCheckedChange = model.onSetFollowsWatched,
        )
        if (model.hasFailedToChange) FormMessage("Couldn't change this. Check your connection and try again.", isError = true)
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text("Done") }
        }
    }
}

@Composable
private fun EpisodeRow(episode: NewEpisode) {
    val url = "/media/${episode.metadataId}"
    Li({ classes("as-list-row") }) {
        CardLink(url, {
            classes("as-list-picture")
            // The title next to it has the same target.
            attr("tabindex", "-1")
            attr("aria-hidden", "true")
        }) {
            val showId = episode.showId
            PosterImage(listOf(CardImage(episode.metadataId), CardImage(showId, ImageType.BACKDROP), CardImage(showId)), "", 480)
        }
        Div({ classes("as-list-text") }) {
            H3 { CardLink(url, {}) { Text(episode.showTitle) } }
            P { Text(episode.details) }
        }
        if (episode.isNew) Span({ classes("as-list-tag", "is-new") }) { Text("New") }
    }
}
