/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.jobs

import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.api.Notification
import anystream.models.api.PreviewActivityView
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

@SingleIn(ServerScope::class)
@Inject
class PreviewActivityTracker(
    private val bus: NotificationBus,
) {
    private val active = MutableStateFlow<List<PreviewActivityView>>(emptyList())

    fun snapshot(): List<PreviewActivityView> = active.value

    suspend fun track(
        activity: PreviewActivityView,
        work: suspend () -> Unit,
    ) {
        while (true) {
            val current = active.value
            if (current.any { it.mediaLinkId == activity.mediaLinkId }) return
            if (active.compareAndSet(current, current + activity)) break
        }
        try {
            bus.emit(Notification.LibraryActivityChanged(activity.libraryId))
            work()
        } finally {
            active.update { items -> items.filterNot { it.mediaLinkId == activity.mediaLinkId } }
            bus.tryEmit(Notification.LibraryActivityChanged(activity.libraryId))
        }
    }
}
