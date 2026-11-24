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
package anystream.service.stream

import anystream.data.UserMediaStateQueries
import anystream.db.WatchedMediaDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** What users change about the titles they have watched, also while these are played. */
@SingleIn(ServerScope::class)
@Inject
class WatchedStateService(
    private val streamService: StreamService,
    private val userMediaStateQueries: UserMediaStateQueries,
    private val watchedMediaDao: WatchedMediaDao,
) {
    /** @return false when the user can't see such a title. */
    suspend fun setWatched(
        userId: UserId,
        metadataId: MetadataId,
        access: ContentAccess,
        isWatched: Boolean,
    ): Boolean {
        // Episodes that are still to come have to show up as new.
        val titles = userMediaStateQueries.findTitles(metadataId, access, includeSpecials = false, includeUnreleased = !isWatched)
            ?: return false
        streamService.changeWatched(userId, titles.ids, isWatched) {
            watchedMediaDao.setWatched(userId, titles.ids, isWatched)
        }
        return true
    }

    /** @return false when the user can't see such a title. */
    suspend fun removeFromWatching(
        userId: UserId,
        metadataId: MetadataId,
        access: ContentAccess,
    ): Boolean {
        val titles = userMediaStateQueries.findTitles(metadataId, access, includeSpecials = true) ?: return false
        streamService.removePositions(userId, titles.ids) {
            watchedMediaDao.removePositions(userId, titles.ids, metadataId.takeIf { titles.type == MediaType.TV_SHOW })
        }
        return true
    }
}
