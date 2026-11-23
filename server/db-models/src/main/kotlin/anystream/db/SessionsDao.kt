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

import anystream.db.tables.records.SessionRecord
import anystream.db.tables.references.SESSION
import anystream.db.tables.references.USER
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.Session
import anystream.models.SessionId
import anystream.models.User
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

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

    suspend fun exists(id: SessionId): Boolean {
        return db.fetchCountAsync(SESSION, SESSION.ID.eq(id)) > 0
    }

    suspend fun fetchSessions(userId: UserId): List<Session> {
        return db
            .selectFrom(SESSION)
            .where(SESSION.USER_ID.eq(userId))
            .awaitInto()
    }

    /**
     * Returns false when the user was disabled or deleted since their login began,
     * or when something else ended all their sessions, see [User.loginVersion].
     */
    suspend fun insert(
        session: Session,
        loginVersion: Int,
    ): Boolean {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isAllowed = tx
                .update(USER)
                .set(USER.LAST_LOGIN_AT, session.createdAt)
                .where(USER.ID.eq(session.userId))
                .and(USER.DISABLED.isFalse)
                .and(USER.LOGIN_VERSION.eq(loginVersion))
                .awaitFirstOrNull() == 1
            if (isAllowed) tx.insertInto(SESSION).set(SessionRecord(session)).awaitFirstOrNull()
            isAllowed
        }
    }

    /** Keeps what is known about the device when it no longer tells. */
    suspend fun updateLastSeen(
        id: SessionId,
        lastSeenAt: Instant,
        deviceName: String?,
        client: String?,
    ) {
        db
            .update(SESSION)
            .set(SESSION.LAST_SEEN_AT, lastSeenAt)
            .run { if (deviceName == null) this else set(SESSION.DEVICE_NAME, deviceName) }
            .run { if (client == null) this else set(SESSION.CLIENT, client) }
            .where(SESSION.ID.eq(id))
            .awaitFirstOrNull()
    }

    suspend fun delete(id: SessionId) {
        db
            .deleteFrom(SESSION)
            .where(SESSION.ID.eq(id))
            .awaitFirstOrNull()
    }

    suspend fun deleteOfUser(
        userId: UserId,
        publicId: String,
    ): Boolean {
        return db
            .deleteFrom(SESSION)
            .where(SESSION.USER_ID.eq(userId))
            .and(SESSION.PUBLIC_ID.eq(publicId))
            .awaitFirstOrNull() == 1
    }

    suspend fun deleteOthers(
        userId: UserId,
        keep: SessionId,
    ) {
        db
            .deleteFrom(SESSION)
            .where(SESSION.USER_ID.eq(userId))
            .and(SESSION.ID.ne(keep))
            .awaitFirstOrNull()
    }
}
