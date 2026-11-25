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

import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.util.awaitInto
import anystream.models.MetadataId
import anystream.models.UserListId
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.max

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
    return insertInto(USER_LIST_ITEM, USER_LIST_ITEM.LIST_ID, USER_LIST_ITEM.METADATA_ID, USER_LIST_ITEM.POSITION)
        .apply { ids.forEachIndexed { index, id -> values(listId, id, end + index + 1) } }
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
