/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.service.acquisition

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.automation.AutomationState
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val MIN_INTERVAL = 1.seconds

/**
 * Tells the clients that a download, a wanted title or the automatic downloads have changed, at most once per second. They load
 * what they show again then.
 */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionNotifier(
    states: AcquisitionStates,
    wantedItems: WantedItems,
    wantedDownloads: WantedDownloads,
    automation: AutomationState,
    bus: NotificationBus,
    scope: CoroutineScope,
) {
    init {
        // What changes in the meantime becomes one more notification.
        val changed = Channel<Unit>(Channel.CONFLATED)
        // They listen before anything can change.
        listOf(states.changes, wantedItems.changes, wantedDownloads.changes, automation.changes).forEach { changes ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) { changes.collect { changed.send(Unit) } }
        }
        scope.launch {
            for (change in changed) {
                bus.emit(Notification.AcquisitionsChanged)
                delay(MIN_INTERVAL)
            }
        }
    }
}
