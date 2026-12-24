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
package anystream.service

import anystream.db.PlaylistShareDao
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Tells everybody who sees a playlist that it is different now. */
@SingleIn(ServerScope::class)
@Inject
class PlaylistNotifier(
    private val shareDao: PlaylistShareDao,
    private val bus: NotificationBus,
) {
    suspend fun changed(playlistId: UserListId) = notify(playlistId, shareDao.findViewers(playlistId))

    /**
     * Also tells those who don't see it anymore after the [change].
     *
     * @param change returns null or false when nothing was changed.
     */
    suspend fun <T> announce(
        playlistId: UserListId,
        change: suspend () -> T,
    ): T {
        val viewers = shareDao.findViewers(playlistId)
        val result = change()
        if (result != null && result != false) notify(playlistId, (viewers + shareDao.findViewers(playlistId)).distinct())
        return result
    }

    private suspend fun notify(
        playlistId: UserListId,
        viewers: List<UserId>,
    ) = viewers.forEach { bus.emit(Notification.PlaylistChanged(it, playlistId)) }
}
