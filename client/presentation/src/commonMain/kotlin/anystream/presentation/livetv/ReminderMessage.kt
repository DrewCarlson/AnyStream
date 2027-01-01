/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.presentation.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.models.UserId
import anystream.models.api.TvReminder
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppNotice
import anystream.routing.Routes
import kotlin.time.Instant

/**
 * Tells that a program starts, on every page and while something plays.
 *
 * @param openRoute the page that is shown, null when the user sees another one.
 * @param onWatch plays the channel of the program.
 */
@Composable
internal fun reminderMessage(
    client: AnyStreamClient,
    userId: UserId?,
    openRoute: Routes?,
    onWatch: (TvReminder) -> Unit,
): AppMessage? {
    val reminders = client.tvReminders
    val due by reminders.due.collectAsState()
    val reminder = due?.takeIf { userId != null } ?: return null
    // The text doesn't change while it is shown.
    val notice = remember(reminder.airing.id) { reminder.toNotice(client.liveTv.now()) }
    val isWatching = (openRoute as? Routes.Player)?.airing?.channel?.id == reminder.channel.id
    LaunchedEffect(reminder, isWatching) { if (isWatching) reminders.markTold(reminder) }
    if (isWatching) return null
    return AppMessage(
        notice = notice,
        wasTold = { reminders.wasTold(reminder) },
        onShown = { reminders.markTold(reminder) },
        onOpen = {
            reminders.markTold(reminder)
            onWatch(reminder)
        },
        openLabel = "Watch",
        onDismiss = { reminders.markTold(reminder) },
    )
}

internal fun TvReminder.toNotice(now: Long): AppNotice =
    AppNotice(
        title = listOfNotNull(airing.title, airing.episode).joinToString(" · "),
        text = (if (now < airing.start) "Starts soon on " else "On now on ") + channel.name,
        opens = Routes.LiveTv,
        until = Instant.fromEpochMilliseconds(airing.start),
    )
