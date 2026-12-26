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
import anystream.db.AudiobookDao
import anystream.db.BookDao
import anystream.db.WatchedMediaDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Longer than any client offers to undo it. */
private val UNDO_TIME = 5.minutes

/** What users change about the titles they have watched or read, also while these are played. */
@SingleIn(ServerScope::class)
@Inject
class WatchedStateService(
    private val streamService: StreamService,
    private val userMediaStateQueries: UserMediaStateQueries,
    private val watchedMediaDao: WatchedMediaDao,
    private val bookDao: BookDao,
    private val audiobookDao: AudiobookDao,
) {
    private class Removal(
        val positions: List<PlaybackState>,
        val expiresAt: TimeMark = TimeSource.Monotonic.markNow() + UNDO_TIME,
    )

    private val removals = ConcurrentHashMap<Pair<UserId, MetadataId>, Removal>()

    /** @return false when the user can't see such a title. */
    suspend fun setWatched(
        userId: UserId,
        metadataId: MetadataId,
        access: ContentAccess,
        isWatched: Boolean,
    ): Boolean {
        // Episodes that are still to come have to show up as new.
        val titles = userMediaStateQueries.findTitles(metadataId, access, includeSpecials = false, includeUnreleased = !isWatched)
            ?: return setFinished(userId, metadataId, access, isWatched)
        streamService.changeWatched(userId, titles.ids, isWatched) {
            watchedMediaDao.setWatched(userId, titles.ids, isWatched)
        }
        return true
    }

    /** @return false when it isn't a book that the user can see. */
    private suspend fun setFinished(
        userId: UserId,
        bookId: MetadataId,
        access: ContentAccess,
        isFinished: Boolean,
    ): Boolean {
        when {
            bookDao.findFiles(bookId, access).isNotEmpty() -> bookDao.setFinished(userId, bookId, isFinished)

            audiobookDao
                .findByIds(
                    listOf(bookId),
                    access,
                    userId = null,
                ).isNotEmpty() -> streamService.changeWatched(userId, listOf(bookId), isFinished) {
                audiobookDao.setFinished(userId, bookId, isFinished)
            }

            else -> return false
        }
        return true
    }

    /**
     * Mark all episodes of the show before [episodeId].
     *
     * @return false when the user can't see such an episode.
     */
    suspend fun setPreviousWatched(
        userId: UserId,
        episodeId: MetadataId,
        access: ContentAccess,
    ): Boolean {
        val ids = userMediaStateQueries.findPreviousEpisodes(episodeId, access) ?: return false
        streamService.changeWatched(userId, ids, isWatched = true) {
            watchedMediaDao.setWatched(userId, ids, isWatched = true)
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
        removals.values.removeIf { it.expiresAt.hasPassedNow() }
        streamService.removePositions(userId, titles.ids) {
            val positions = watchedMediaDao.removePositions(userId, titles.ids, metadataId.takeIf { titles.type == MediaType.TV_SHOW })
            removals[userId to metadataId] = Removal(positions)
        }
        return true
    }

    /**
     * Undo [removeFromWatching], for a few minutes.
     *
     * @return false when it is too late or the user can't see such a title.
     */
    suspend fun restoreToWatching(
        userId: UserId,
        metadataId: MetadataId,
        access: ContentAccess,
    ): Boolean {
        if (userMediaStateQueries.findTitles(metadataId, access, includeSpecials = true) == null) return false
        val removal = removals.remove(userId to metadataId)?.takeUnless { it.expiresAt.hasPassedNow() } ?: return false
        watchedMediaDao.restorePositions(userId, metadataId, removal.positions)
        return true
    }
}
