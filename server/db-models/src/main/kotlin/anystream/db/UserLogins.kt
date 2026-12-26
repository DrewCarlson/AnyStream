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

import anystream.db.tables.references.SESSION
import anystream.db.tables.references.USER
import anystream.models.SessionId
import anystream.models.UserId
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext

/**
 * The sessions of the user and of the profiles they manage, and those on devices where they switched to an account that
 * was added to their household.
 */
internal fun isSessionOf(userId: UserId): Condition = SESSION.USER_ID.`in`(selectHousehold(userId)).or(isStartedBy(userId))

/** The sessions of others on devices where the user signed in, which are the only ones that store them as `ownerId`. */
internal fun isStartedBy(userId: UserId): Condition = SESSION.DATA.contains("\"ownerId\":\"${userId.value}\"")

/**
 * Deletes the sessions of the user, and refuses those of logins that are not finished yet. This includes the profiles
 * they manage and the added accounts on their devices, which could switch back to them.
 */
internal suspend fun DSLContext.endLogins(
    userId: UserId,
    keepSession: SessionId? = null,
) {
    refuseUnfinishedLogins(userId)
    deleteFrom(SESSION)
        .where(isSessionOf(userId))
        .run { if (keepSession == null) this else and(SESSION.ID.ne(keepSession)) }
        .awaitFirstOrNull()
}

internal suspend fun DSLContext.refuseUnfinishedLogins(userId: UserId) {
    update(USER)
        .set(USER.LOGIN_VERSION, USER.LOGIN_VERSION.plus(1))
        .where(isInHousehold(userId))
        .awaitFirstOrNull()
}
