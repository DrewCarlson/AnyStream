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

@SingleIn(ServerScope::class)
@Inject
class PreviewActivityTracker(
    private val bus: NotificationBus,
) {
    @Volatile
    private var active: List<PreviewActivityView> = emptyList()

    fun snapshot(): List<PreviewActivityView> = active

    suspend fun track(
        activity: PreviewActivityView,
        work: suspend () -> Unit,
    ) {
        val isNew = change { items -> if (items.any { it.mediaLinkId == activity.mediaLinkId }) items else items + activity }
        if (!isNew) return
        try {
            work()
        } finally {
            change { items -> items.filterNot { it.mediaLinkId == activity.mediaLinkId } }
        }
    }

    /** Tells about the changes in their order. Returns false when nothing changed. */
    @Synchronized
    private fun change(transform: (List<PreviewActivityView>) -> List<PreviewActivityView>): Boolean {
        val changed = transform(active)
        if (changed == active) return false
        active = changed
        bus.tryEmit(Notification.PreviewsChanged(changed))
        return true
    }
}
