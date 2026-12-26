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
package anystream.client.api

import anystream.models.api.ActivitySnapshot
import anystream.models.api.Notification
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the server works on right now. The server sends all of it with each change, so nothing has to be loaded. */
class ActivityStatus(
    core: AnyStreamApiCore,
    notifications: Flow<Notification>,
) {
    private val current = MutableStateFlow<ActivitySnapshot?>(null)

    /** Null while it isn't known, the user can't see it or the server is too old. */
    val snapshot: StateFlow<ActivitySnapshot?> = current.asStateFlow()

    init {
        core.scope.launch {
            notifications.collect { notification ->
                when (notification) {
                    // The next connection can be to a server that was started again, with lower revisions.
                    is Notification.SessionReady -> {
                        current.value = null
                    }

                    is Notification.ActivityChanged -> {
                        val shown = current.value
                        if (shown == null || notification.snapshot.revision >= shown.revision) current.value = notification.snapshot
                    }

                    else -> {}
                }
            }
        }
        core.scope.launch {
            var token = core.sessionManager.fetchToken()
            core.sessionManager.tokenFlow.collect { newToken ->
                if (newToken != token) current.value = null
                token = newToken
            }
        }
    }
}
