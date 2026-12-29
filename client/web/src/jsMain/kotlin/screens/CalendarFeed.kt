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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.NewEpisodesApiClient
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.api.CalendarFeedResponse
import anystream.screens.settings.sections.SettingsButton
import anystream.util.copyLink
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text

/** The address for calendar apps. */
internal class CalendarFeed {
    var response by mutableStateOf<CalendarFeedResponse?>(null)

    /** Not for older servers, and not for users who can't have one. */
    val isAvailable: Boolean get() = response != null
}

@Composable
internal fun rememberCalendarFeed(): CalendarFeed {
    val newEpisodes = LocalAnyStreamClient.current.newEpisodes
    val feed = remember(newEpisodes) { CalendarFeed() }
    LaunchedEffect(feed) {
        try {
            feed.response = newEpisodes.getCalendar()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The page is useful without it.
        }
    }
    return feed
}

@Composable
internal fun CalendarFeedControls(feed: CalendarFeed) {
    val newEpisodes = LocalAnyStreamClient.current.newEpisodes
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var isChanging by remember { mutableStateOf(false) }

    fun change(block: suspend NewEpisodesApiClient.() -> CalendarFeedResponse) {
        isChanging = true
        scope.launch {
            try {
                feed.response = newEpisodes.block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't change the calendar link", ToastLevel.Error, "Check your connection and try again.")
            } finally {
                isChanging = false
            }
        }
    }

    val path = feed.response?.path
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
            SettingsButton("Create a link", isEnabled = !isChanging) { change { renewCalendar() } }
        } else {
            SettingsButton("Copy link", isEnabled = !isChanging) { copyLink(window.location.origin + path, toaster) }
            SettingsButton("Replace link", isEnabled = !isChanging) { change { renewCalendar() } }
            SettingsButton("Remove link", isEnabled = !isChanging, isDangerous = true) {
                change {
                    removeCalendar()
                    CalendarFeedResponse()
                }
            }
        }
    }
}
