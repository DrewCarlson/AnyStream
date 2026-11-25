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
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

/** The movies and shows that users want to watch. */
@SingleIn(ServerScope::class)
@Inject
class WatchlistDao(
    private val db: DSLContext,
) {
    /** Last added first. */
    suspend fun findTitles(
        userId: UserId,
        access: ContentAccess,
    ): List<Metadata> =
        db
            .select(METADATA)
            .from(USER_LIST_ITEM)
            .join(METADATA)
            .on(METADATA.ID.eq(USER_LIST_ITEM.METADATA_ID))
            .where(USER_LIST_ITEM.LIST_ID.`in`(watchlistId(userId)), access.allowsTitle())
            .orderBy(USER_LIST_ITEM.POSITION.desc())
            .awaitInto()

    suspend fun contains(
        userId: UserId,
        metadataId: MetadataId,
    ): Boolean =
        db.fetchCountAsync(
            USER_LIST_ITEM,
            USER_LIST_ITEM.LIST_ID.`in`(watchlistId(userId)),
            USER_LIST_ITEM.METADATA_ID.eq(metadataId),
        ) > 0

    /** @return whether [metadataId] is a movie or show that the user can see. */
    suspend fun add(
        userId: UserId,
        metadataId: MetadataId,
        access: ContentAccess,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (!tx.isListable(metadataId, access)) return@transactionCoroutine false
            tx
                .insertInto(USER_LIST)
                .set(USER_LIST.ID, UserListId(ObjectId.next()))
                .set(USER_LIST.USER_ID, userId)
                .set(USER_LIST.CREATED_AT, Clock.System.now())
                .onConflictDoNothing()
                .awaitFirstOrNull()
            val listId = tx
                .select(USER_LIST.ID)
                .from(USER_LIST)
                .where(isWatchlistOf(userId))
                .awaitInto<UserListId>()
                .single()
            tx.appendToList(listId, listOf(metadataId))
            true
        }

    /** @return whether [metadataId] is a movie or show that the user can see. */
    suspend fun remove(
        userId: UserId,
        metadataId: MetadataId,
        access: ContentAccess,
    ): Boolean {
        if (!db.isListable(metadataId, access)) return false
        db
            .deleteFrom(USER_LIST_ITEM)
            .where(USER_LIST_ITEM.LIST_ID.`in`(watchlistId(userId)), USER_LIST_ITEM.METADATA_ID.eq(metadataId))
            .awaitFirstOrNull()
        return true
    }

    private suspend fun DSLContext.isListable(
        metadataId: MetadataId,
        access: ContentAccess,
    ): Boolean =
        fetchCountAsync(
            METADATA,
            METADATA.ID.eq(metadataId),
            METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW),
            access.allowsTitle(),
        ) > 0

    private fun isWatchlistOf(userId: UserId) = USER_LIST.USER_ID.eq(userId).and(USER_LIST.NAME.isNull)

    private fun watchlistId(userId: UserId) = select(USER_LIST.ID).from(USER_LIST).where(isWatchlistOf(userId))
}
