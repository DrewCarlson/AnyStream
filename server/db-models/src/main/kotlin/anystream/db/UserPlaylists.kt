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

import anystream.db.tables.references.METADATA
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.util.awaitInto
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.util.ObjectId
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.lower
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

private const val POSTER_COUNT = 4

/** What a playlist is made of. No player goes on from a video to a track. */
internal enum class UserListKind { VIDEO, MUSIC }

/** What playlists of every kind have in common. Everything is null or false for one of another user or kind. */
abstract class UserPlaylists internal constructor(
    protected val db: DSLContext,
    private val kind: UserListKind,
) {
    /** Restricts a query of [METADATA] to the titles that count for the size of a playlist. */
    protected abstract fun isShown(access: ContentAccess): Condition

    /** By their names. */
    suspend fun findAll(
        userId: UserId,
        access: ContentAccess,
    ): List<Playlist> = findPlaylists(USER_LIST.USER_ID.eq(userId), access)

    suspend fun find(
        userId: UserId,
        playlistId: UserListId,
        access: ContentAccess,
    ): Playlist? = findPlaylists(isOwned(userId, playlistId), access).singleOrNull()

    private suspend fun findPlaylists(
        condition: Condition,
        access: ContentAccess,
    ): List<Playlist> =
        db
            .select(USER_LIST.ID, USER_LIST.NAME, METADATA.ID, METADATA.ROOT_ID)
            .from(USER_LIST)
            .leftJoin(USER_LIST_ITEM)
            .on(USER_LIST_ITEM.LIST_ID.eq(USER_LIST.ID))
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(USER_LIST_ITEM.METADATA_ID), isShown(access))
            .where(condition, USER_LIST.NAME.isNotNull, USER_LIST.KIND.eq(kind.name))
            .orderBy(lower(USER_LIST.NAME), USER_LIST.ID, USER_LIST_ITEM.POSITION)
            .fetchAsync()
            .await()
            .groupBy { it.value1()!! }
            .map { (id, rows) ->
                // An empty playlist is one row without a title.
                val titles = rows.filter { it.value3() != null }
                Playlist(
                    id = id,
                    name = rows.first().value2()!!,
                    size = titles.size,
                    posterIds = titles.mapNotNull { it.value4() ?: it.value3() }.distinct().take(POSTER_COUNT),
                )
            }

    suspend fun create(
        userId: UserId,
        name: String,
    ): Playlist {
        val id = UserListId(ObjectId.next())
        db
            .insertInto(USER_LIST)
            .set(USER_LIST.ID, id)
            .set(USER_LIST.USER_ID, userId)
            .set(USER_LIST.NAME, name)
            .set(USER_LIST.KIND, kind.name)
            .set(USER_LIST.CREATED_AT, Clock.System.now())
            .awaitFirstOrNull()
        return Playlist(id, name, size = 0)
    }

    suspend fun rename(
        userId: UserId,
        playlistId: UserListId,
        name: String,
    ): Boolean =
        db
            .update(USER_LIST)
            .set(USER_LIST.NAME, name)
            .where(isOwned(userId, playlistId))
            .awaitFirstOrNull() == 1

    suspend fun delete(
        userId: UserId,
        playlistId: UserListId,
    ): Boolean =
        db
            .deleteFrom(USER_LIST)
            .where(isOwned(userId, playlistId))
            .awaitFirstOrNull() == 1

    suspend fun remove(
        userId: UserId,
        playlistId: UserListId,
        metadataId: MetadataId,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.isOwner(userId, playlistId) &&
                tx.deleteFrom(USER_LIST_ITEM).where(isItem(playlistId, metadataId)).awaitFirstOrNull() == 1
        }

    /**
     * Moves a title in front of [before], or to the end without it.
     *
     * @return whether both are in the playlist.
     */
    suspend fun move(
        userId: UserId,
        playlistId: UserListId,
        metadataId: MetadataId,
        before: MetadataId?,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()

            suspend fun findPosition(id: MetadataId) =
                tx
                    .select(USER_LIST_ITEM.POSITION)
                    .from(USER_LIST_ITEM)
                    .where(isItem(playlistId, id))
                    .awaitInto<Int>()
                    .singleOrNull()

            if (!tx.isOwner(userId, playlistId) || findPosition(metadataId) == null) return@transactionCoroutine false
            if (before == metadataId) return@transactionCoroutine true
            val position = if (before == null) {
                tx.findEndOfList(playlistId) + 1
            } else {
                val next = findPosition(before) ?: return@transactionCoroutine false
                tx
                    .update(USER_LIST_ITEM)
                    .set(USER_LIST_ITEM.POSITION, USER_LIST_ITEM.POSITION.plus(1))
                    .where(USER_LIST_ITEM.LIST_ID.eq(playlistId), USER_LIST_ITEM.POSITION.ge(next))
                    .awaitFirstOrNull()
                next
            }
            tx
                .update(USER_LIST_ITEM)
                .set(USER_LIST_ITEM.POSITION, position)
                .where(isItem(playlistId, metadataId))
                .awaitFirstOrNull()
            true
        }

    protected suspend fun DSLContext.isOwner(
        userId: UserId,
        playlistId: UserListId,
    ): Boolean =
        select(USER_LIST.ID)
            .from(USER_LIST)
            .where(isOwned(userId, playlistId))
            .awaitInto<UserListId>()
            .isNotEmpty()

    /** The watchlist has no name and isn't changed here. */
    private fun isOwned(
        userId: UserId,
        playlistId: UserListId,
    ): Condition =
        USER_LIST.ID
            .eq(playlistId)
            .and(USER_LIST.USER_ID.eq(userId))
            .and(USER_LIST.NAME.isNotNull)
            .and(USER_LIST.KIND.eq(kind.name))

    private fun isItem(
        playlistId: UserListId,
        metadataId: MetadataId,
    ): Condition = USER_LIST_ITEM.LIST_ID.eq(playlistId).and(USER_LIST_ITEM.METADATA_ID.eq(metadataId))
}
