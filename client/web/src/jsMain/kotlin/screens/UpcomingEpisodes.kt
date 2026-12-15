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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.LocalToaster
import anystream.components.SectionHeader
import anystream.components.ToastLevel
import anystream.models.api.CalendarFeedResponse
import anystream.models.api.UpcomingEpisode
import anystream.presentation.newepisodes.details
import anystream.presentation.newepisodes.groupByAirDate
import anystream.screens.settings.SettingsSubheading
import anystream.screens.settings.sections.SettingsButton
import anystream.util.copyLink
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Clock

/** What airs next, below the episodes that have arrived. */
@Composable
internal fun UpcomingEpisodes(episodes: List<UpcomingEpisode>) {
    if (episodes.isEmpty()) return
    val days = remember(episodes) { episodes.groupByAirDate(Clock.System.now()) }
    SectionHeader("Upcoming")
    days.forEach { (day, dayEpisodes) ->
        key(day) {
            SettingsSubheading(day)
            Ul({ classes("list-unstyled") }) {
                dayEpisodes.forEach { episode ->
                    key(episode.metadataId) {
                        Li({ classes("as-list-row") }) {
                            Div({ classes("as-list-text") }) {
                                CardLink("/media/${episode.metadataId.value}", {}) { Text(episode.showTitle) }
                                P { Text(episode.details) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The address for calendar apps. Nothing is shown when the server is too old for it. */
@Composable
internal fun CalendarFeed() {
    val newEpisodes = LocalAnyStreamClient.current.newEpisodes
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var feed by remember { mutableStateOf<CalendarFeedResponse?>(null) }
    var isChanging by remember { mutableStateOf(false) }
    LaunchedEffect(newEpisodes) {
        try {
            feed = newEpisodes.getCalendar()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The list is useful without it.
        }
    }

    fun change(block: suspend () -> CalendarFeedResponse) {
        isChanging = true
        scope.launch {
            try {
                feed = block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't change the calendar", ToastLevel.Error, "Check your connection and try again.")
            } finally {
                isChanging = false
            }
        }
    }

    val path = (feed ?: return).path
    SectionHeader("Calendar")
    P({ classes("text-secondary") }) {
        Text(
            if (path == null) {
                "See upcoming episodes in the calendar on your phone or computer."
            } else {
                "Subscribe to this link in your calendar app. Everyone who has the link can see your upcoming episodes."
            },
        )
    }
    Div({ classes("d-flex", "flex-wrap", "gap-2") }) {
        if (path == null) {
            SettingsButton("Create a link", isEnabled = !isChanging) { change(newEpisodes::renewCalendar) }
        } else {
            SettingsButton("Copy link", isEnabled = !isChanging) { copyLink(window.location.origin + path, toaster) }
            SettingsButton("Replace link", isEnabled = !isChanging) { change(newEpisodes::renewCalendar) }
            SettingsButton("Remove link", isEnabled = !isChanging, isDangerous = true) {
                change {
                    newEpisodes.removeCalendar()
                    CalendarFeedResponse()
                }
            }
        }
    }
}
