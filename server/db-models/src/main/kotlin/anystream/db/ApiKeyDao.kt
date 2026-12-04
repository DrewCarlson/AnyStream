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

import anystream.db.tables.records.ApiKeyRecord
import anystream.db.tables.references.API_KEY
import anystream.db.tables.references.USER
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ApiKey
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import kotlin.time.Instant

@SingleIn(ServerScope::class)
@Inject
class ApiKeyDao(
    private val db: DSLContext,
) {
    /** Null when there is no such key, or when its user or who manages them is disabled. */
    suspend fun find(keyHash: String): ApiKey? {
        val owner = USER.`as`("owner")
        return db
            .select(API_KEY.asterisk())
            .from(API_KEY)
            .join(USER)
            .on(USER.ID.eq(API_KEY.USER_ID))
            .leftJoin(owner)
            .on(owner.ID.eq(USER.HOUSEHOLD_ID))
            .where(API_KEY.KEY_HASH.eq(keyHash))
            .and(USER.DISABLED.isFalse)
            .and(owner.ID.isNull.or(owner.DISABLED.isFalse))
            .awaitFirstOrNullInto()
    }

    /** The newest first. */
    suspend fun findAll(userId: UserId): List<ApiKey> {
        return db
            .selectFrom(API_KEY)
            .where(API_KEY.USER_ID.eq(userId))
            .awaitInto<ApiKey>()
            .sortedByDescending(ApiKey::createdAt)
    }

    suspend fun insert(key: ApiKey) {
        db.insertInto(API_KEY).set(ApiKeyRecord(key)).awaitFirstOrNull()
    }

    suspend fun updateLastUsed(
        id: String,
        lastUsedAt: Instant,
    ) {
        db
            .update(API_KEY)
            .set(API_KEY.LAST_USED_AT, lastUsedAt)
            .where(API_KEY.ID.eq(id))
            .awaitFirstOrNull()
    }

    /** Returns false when the user has no such key. */
    suspend fun delete(
        userId: UserId,
        id: String,
    ): Boolean {
        return db
            .deleteFrom(API_KEY)
            .where(API_KEY.USER_ID.eq(userId))
            .and(API_KEY.ID.eq(id))
            .awaitFirstOrNull() == 1
    }
}
