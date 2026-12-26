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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val MIN_INTERVAL = 1.seconds

/** For apps that don't know the activity of the whole server yet, see [Notification.ActivityChanged]. */
@SingleIn(ServerScope::class)
@Inject
class PreviewActivityTracker(
    bus: NotificationBus,
    scope: CoroutineScope,
) {
    private val active = MutableStateFlow<List<PreviewActivityView>>(emptyList())

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            active.drop(1).collect { previews ->
                bus.tryEmit(Notification.PreviewsChanged(previews))
                delay(MIN_INTERVAL)
            }
        }
    }

    fun snapshot(): List<PreviewActivityView> = active.value

    suspend fun track(
        activity: PreviewActivityView,
        work: suspend () -> Unit,
    ) {
        if (!add(activity)) return
        try {
            work()
        } finally {
            active.update { previews -> previews.filterNot { it.mediaLinkId == activity.mediaLinkId } }
        }
    }

    /** Returns false when the pictures of the video are created already. */
    private fun add(activity: PreviewActivityView): Boolean {
        while (true) {
            val previews = active.value
            if (previews.any { it.mediaLinkId == activity.mediaLinkId }) return false
            if (active.compareAndSet(previews, previews + activity)) return true
        }
    }
}
