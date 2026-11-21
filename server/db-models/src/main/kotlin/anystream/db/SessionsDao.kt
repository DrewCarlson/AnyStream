/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.db.tables.references.SESSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.di.ServerScope
import anystream.models.SessionId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext

@SingleIn(ServerScope::class)
@Inject
class SessionsDao(
    private val db: DSLContext,
) {
    suspend fun find(id: SessionId): String? {
        return db
            .select(SESSION.DATA)
            .from(SESSION)
            .where(SESSION.ID.eq(id))
            .awaitFirstOrNullInto()
    }

    suspend fun insertOrUpdate(
        id: SessionId,
        userId: UserId,
        data: String,
    ) {
        db
            .insertInto(SESSION, SESSION.ID, SESSION.USER_ID, SESSION.DATA)
            .values(id, userId, data)
            .onDuplicateKeyUpdate()
            .set(SESSION.USER_ID, userId)
            .set(SESSION.DATA, data)
            .where(SESSION.ID.eq(id))
            .awaitFirstOrNull()
    }

    /** Returns false when the session no longer exists. */
    suspend fun update(
        id: SessionId,
        userId: UserId,
        data: String,
    ): Boolean {
        return db
            .update(SESSION)
            .set(SESSION.USER_ID, userId)
            .set(SESSION.DATA, data)
            .where(SESSION.ID.eq(id))
            .awaitFirstOrNull() == 1
    }

    suspend fun delete(id: SessionId) {
        db
            .deleteFrom(SESSION)
            .where(SESSION.ID.eq(id))
            .awaitFirstOrNull()
    }
}
