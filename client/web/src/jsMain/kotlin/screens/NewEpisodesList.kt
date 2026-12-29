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
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.Dialog
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.PosterImage
import anystream.components.SectionHeader
import anystream.models.ImageType
import anystream.models.api.NewEpisode
import anystream.presentation.calendar.toCalendarDays
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.newepisodes.details
import anystream.presentation.newepisodes.groupByDay
import anystream.screens.calendar.CalendarCards
import anystream.screens.settings.SettingsSubheading
import anystream.screens.settings.SettingsToggleRow
import anystream.screens.settings.sections.FormMessage
import kotlinx.datetime.LocalDate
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

/** What arrived of the shows that the user follows, and what airs next. */
@Composable
internal fun NewEpisodesList(
    model: NewEpisodesScreenModel,
    today: LocalDate,
) {
    val episodes = model.episodes
    val failure = model.failure
    when {
        episodes != null -> Episodes(model, episodes, today)
        failure != null -> ErrorState(failure.removeSuffix("."), body = null, model.onRetry)
        else -> Loading { ListRowsSkeleton() }
    }
}

@Composable
private fun Episodes(
    model: NewEpisodesScreenModel,
    episodes: List<NewEpisode>,
    today: LocalDate,
) {
    if (episodes.isEmpty()) {
        EmptyState("bi-bell", "No new episodes", "New episodes of shows you follow appear here.")
    }
    val days = remember(episodes, today) { episodes.groupByDay(Clock.System.now()) }
    days.forEach { (day, dayEpisodes) ->
        key(day) {
            SectionHeader(day)
            Ul({ classes("list-unstyled") }) {
                dayEpisodes.forEach { episode -> key(episode.metadataId) { EpisodeRow(episode) } }
            }
        }
    }
    if (model.upcoming.isNotEmpty()) {
        SectionHeader("Upcoming")
        val upcoming = remember(model.upcoming, today) { model.upcoming.toCalendarDays(today) }
        upcoming.forEach { day ->
            key(day.date) {
                SettingsSubheading(day.label)
                CalendarCards(day.items)
            }
        }
    }
    model.failure?.let { ErrorBar(it, model.onRetry) }
}

@Composable
internal fun FollowedShowsDialog(
    model: NewEpisodesScreenModel,
    onClose: () -> Unit,
) {
    Dialog("Followed shows", onClose) {
        SettingsToggleRow(
            label = "Follow shows you watch",
            description = "You can also follow shows from their pages",
            checked = model.followsWatched,
            onCheckedChange = model.onSetFollowsWatched,
        )
        if (model.hasFailedToChange) FormMessage("Couldn't save your change. Check your connection and try again.", isError = true)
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
