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
package anystream.db

import anystream.data.hasFile
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

/** Tracks that users play in an order of their own. */
@SingleIn(ServerScope::class)
@Inject
class MusicPlaylistDao(
    db: DSLContext,
    private val musicDao: MusicDao,
) : UserPlaylists(db, UserListKind.MUSIC) {
    override fun isShown(access: ContentAccess): Condition = hasFile(METADATA.ID, access)

    /** With the tracks that can be played, the others keep their place. */
    suspend fun findWithTracks(
        userId: UserId,
        playlistId: UserListId,
        access: ContentAccess,
    ): MusicPlaylistResponse? {
        val playlist = find(userId, playlistId, access) ?: return null
        val ids = db
            .select(USER_LIST_ITEM.METADATA_ID)
            .from(USER_LIST_ITEM)
            .where(USER_LIST_ITEM.LIST_ID.eq(playlistId))
            .orderBy(USER_LIST_ITEM.POSITION)
            .awaitInto<MetadataId>()
        return MusicPlaylistResponse(playlist, musicDao.findTracksById(ids, access))
    }

    /**
     * Adds a track to the end, or all tracks of an album or artist.
     *
     * @return how many of them are new, null if the user doesn't know the title or playlist.
     */
    suspend fun add(
        userId: UserId,
        playlistId: UserListId,
        metadataId: MetadataId,
        access: ContentAccess,
    ): Int? {
        val tracks = musicDao.findTracksOf(metadataId, access)
        if (tracks.isEmpty()) return null
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.isOwner(userId, playlistId)) tx.appendToList(playlistId, tracks.map(MusicTrack::id)) else null
        }
    }

    /** Adds those of [trackIds] that the user can play to the end. False if the user doesn't have the playlist. */
    suspend fun addTracks(
        userId: UserId,
        playlistId: UserListId,
        trackIds: List<MetadataId>,
        access: ContentAccess,
    ): Boolean {
        val tracks = musicDao.findTracksById(trackIds.distinct(), access)
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.isOwner(userId, playlistId).also { if (it) tx.appendToList(playlistId, tracks.map(MusicTrack::id)) }
        }
    }

    /** Like [addTracks], but without the tracks that the user saw in it before. */
    suspend fun replaceTracks(
        userId: UserId,
        playlistId: UserListId,
        trackIds: List<MetadataId>,
        access: ContentAccess,
    ): Boolean {
        val old = findWithTracks(userId, playlistId, access)?.tracks ?: return false
        val tracks = musicDao.findTracksById(trackIds.distinct(), access)
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (!tx.isOwner(userId, playlistId)) return@transactionCoroutine false
            tx
                .deleteFrom(USER_LIST_ITEM)
                .where(USER_LIST_ITEM.LIST_ID.eq(playlistId), USER_LIST_ITEM.METADATA_ID.`in`(old.map(MusicTrack::id)))
                .awaitFirstOrNull()
            tx.appendToList(playlistId, tracks.map(MusicTrack::id))
            true
        }
    }

    /** When the playlists of the user were created. */
    suspend fun findCreationTimes(userId: UserId): Map<UserListId, Instant> =
        db
            .select(USER_LIST.ID, USER_LIST.CREATED_AT)
            .from(USER_LIST)
            .where(USER_LIST.USER_ID.eq(userId))
            .fetchAsync()
            .await()
            .associate { (id, createdAt) -> id!! to createdAt!! }
}
