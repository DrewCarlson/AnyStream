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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.components.CardLink
import anystream.components.media.MediaBackButton
import anystream.components.media.MediaEmpty
import anystream.components.media.MediaPageError
import anystream.components.media.MediaPageLoading
import anystream.models.api.NewEpisode
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.newepisodes.details
import anystream.presentation.newepisodes.groupByDay
import anystream.screens.settings.SettingsSubheading
import anystream.screens.settings.SettingsToggleRow
import anystream.screens.settings.sections.FormMessage
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Small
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
        failure != null -> MediaPageError(TITLE, failure, model.onRetry)
        else -> MediaPageLoading("Loading new episodes")
    }
}

@Composable
private fun EpisodesPage(
    model: NewEpisodesScreenModel,
    episodes: List<NewEpisode>,
) {
    Div({ classes("as-media-page", "as-media-page-plain") }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({ classes("as-person-header") }) { H1 { Text(TITLE) } }
        }
        Div({ classes("as-person-titles") }) {
            model.failure?.let { FormMessage(it, isError = true) }
            if (model.hasFailedToChange) FormMessage("The setting could not be changed.", isError = true)
            SettingsToggleRow(
                label = "Follow shows that I watch",
                description = "You can follow or leave each show on its page.",
                checked = model.followsWatched,
                onCheckedChange = model.onSetFollowsWatched,
            )
            if (episodes.isEmpty()) MediaEmpty("Episodes of the shows you follow appear here when they arrive.")
            val days = remember(episodes) { episodes.groupByDay(Clock.System.now()) }
            days.forEach { (day, dayEpisodes) ->
                key(day) {
                    SettingsSubheading(day)
                    Ul({ classes("list-unstyled", "mb-3") }) {
                        dayEpisodes.forEach { episode -> key(episode.metadataId) { EpisodeRow(episode) } }
                    }
                }
            }
            UpcomingEpisodes(model.upcoming)
            CalendarFeed()
        }
    }
}

@Composable
private fun EpisodeRow(episode: NewEpisode) {
    Li({ classes("d-flex", "align-items-center", "gap-3", "border-bottom", "py-3") }) {
        Div({
            classes("flex-grow-1")
            style { property("overflow-wrap", "anywhere") }
        }) {
            CardLink("/media/${episode.metadataId.value}", {}) { Text(episode.showTitle) }
            Small({ classes("d-block", "text-secondary") }) { Text(episode.details) }
        }
        if (episode.isNew) Span({ classes("badge", "text-bg-primary") }) { Text("New") }
    }
}
