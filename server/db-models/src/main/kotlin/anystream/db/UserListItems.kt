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

import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.util.awaitInto
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.util.ObjectId
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.max
import kotlin.time.Clock

/**
 * Adds [ids] in their order. Those that are in the list already stay where they are. Needs a transaction.
 *
 * @return how many were added.
 */
internal suspend fun DSLContext.appendToList(
    listId: UserListId,
    ids: List<MetadataId>,
): Int {
    if (ids.isEmpty()) return 0
    val end = findEndOfList(listId)
    val insert = insertInto(USER_LIST_ITEM, USER_LIST_ITEM.LIST_ID, USER_LIST_ITEM.METADATA_ID, USER_LIST_ITEM.POSITION)
    return ids
        .foldIndexed(insert) { index, step, id -> step.values(listId, id, end + index + 1) }
        .onConflictDoNothing()
        .awaitFirstOrNull() ?: 0
}

/** The position of the last title, 0 for an empty list. */
internal suspend fun DSLContext.findEndOfList(listId: UserListId): Int =
    select(coalesce(max(USER_LIST_ITEM.POSITION), 0))
        .from(USER_LIST_ITEM)
        .where(USER_LIST_ITEM.LIST_ID.eq(listId))
        .awaitInto<Int>()
        .single()

/** The list without a name. Needs a transaction. */
internal suspend fun DSLContext.findOrCreateWatchlist(userId: UserId): UserListId {
    insertInto(USER_LIST)
        .set(USER_LIST.ID, UserListId(ObjectId.next()))
        .set(USER_LIST.USER_ID, userId)
        .set(USER_LIST.CREATED_AT, Clock.System.now())
        .onConflictDoNothing()
        .awaitFirstOrNull()
    return select(USER_LIST.ID)
        .from(USER_LIST)
        .where(USER_LIST.USER_ID.eq(userId), USER_LIST.NAME.isNull)
        .awaitInto<UserListId>()
        .single()
}
