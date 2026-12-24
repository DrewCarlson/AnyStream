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
import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.tables.references.USER_LIST_SHARE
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
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

private const val POSTER_COUNT = 4

private val ANY_SHARE = USER_LIST_SHARE.`as`("any_share")

/** What a playlist is made of. No player goes on from a video to a track. */
internal enum class UserListKind { VIDEO, MUSIC }

/**
 * What playlists of every kind have in common. Everything is null or false for one that the user doesn't see or may not
 * change, see [PlaylistShareDao], and for one of another kind.
 */
abstract class UserPlaylists internal constructor(
    protected val db: DSLContext,
    private val kind: UserListKind,
) {
    /** Restricts a query of [METADATA] to the titles that count for the size of a playlist. */
    protected abstract fun isShown(access: ContentAccess): Condition

    /** Those of the user and those that others share with them, by their names. */
    suspend fun findAll(
        userId: UserId,
        access: ContentAccess,
    ): List<Playlist> = findPlaylists(userId, isVisible(userId), access)

    suspend fun find(
        userId: UserId,
        playlistId: UserListId,
        access: ContentAccess,
    ): Playlist? = findPlaylists(userId, USER_LIST.ID.eq(playlistId).and(isVisible(userId)), access).singleOrNull()

    private suspend fun findPlaylists(
        userId: UserId,
        condition: Condition,
        access: ContentAccess,
    ): List<Playlist> =
        db
            .select(
                USER_LIST.ID,
                USER_LIST.NAME,
                METADATA.ID,
                METADATA.ROOT_ID,
                USER_LIST.USER_ID,
                USER.DISPLAY_NAME,
                USER_LIST_SHARE.CAN_EDIT,
                field(exists(selectOne().from(ANY_SHARE).where(ANY_SHARE.LIST_ID.eq(USER_LIST.ID)))),
            ).from(USER_LIST)
            .join(USER)
            .on(USER.ID.eq(USER_LIST.USER_ID))
            .leftJoin(USER_LIST_SHARE)
            .on(USER_LIST_SHARE.LIST_ID.eq(USER_LIST.ID), USER_LIST_SHARE.USER_ID.eq(userId))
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
                val list = rows.first()
                val isOwn = list.value5() == userId
                Playlist(
                    id = id,
                    name = list.value2()!!,
                    size = titles.size,
                    posterIds = titles.mapNotNull { it.value4() ?: it.value3() }.distinct().take(POSTER_COUNT),
                    ownerName = list.value6().takeIf { !isOwn },
                    canEdit = isOwn || list.value7() == true,
                    isShared = isOwn && list.value8() == true,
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
            tx.canEdit(userId, playlistId) &&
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

            if (!tx.canEdit(userId, playlistId) || findPosition(metadataId) == null) return@transactionCoroutine false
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

    protected suspend fun DSLContext.canEdit(
        userId: UserId,
        playlistId: UserListId,
    ): Boolean =
        select(USER_LIST.ID)
            .from(USER_LIST)
            .where(isPlaylist(playlistId), isOwnedOrShared(userId, USER_LIST_SHARE.CAN_EDIT.isTrue))
            .awaitInto<UserListId>()
            .isNotEmpty()

    protected fun isVisible(userId: UserId): Condition = isOwnedOrShared(userId, noCondition())

    private fun isOwnedOrShared(
        userId: UserId,
        right: Condition,
    ): Condition =
        USER_LIST.USER_ID.eq(userId).or(
            USER_LIST.ID.`in`(
                select(USER_LIST_SHARE.LIST_ID).from(USER_LIST_SHARE).where(USER_LIST_SHARE.USER_ID.eq(userId), right),
            ),
        )

    private fun isOwned(
        userId: UserId,
        playlistId: UserListId,
    ): Condition = isPlaylist(playlistId).and(USER_LIST.USER_ID.eq(userId))

    /** The watchlist has no name and isn't changed here. */
    private fun isPlaylist(playlistId: UserListId): Condition =
        USER_LIST.ID
            .eq(playlistId)
            .and(USER_LIST.NAME.isNotNull)
            .and(USER_LIST.KIND.eq(kind.name))

    private fun isItem(
        playlistId: UserListId,
        metadataId: MetadataId,
    ): Condition = USER_LIST_ITEM.LIST_ID.eq(playlistId).and(USER_LIST_ITEM.METADATA_ID.eq(metadataId))
}
