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

import anystream.db.tables.references.CALENDAR_FEED
import anystream.di.ServerScope
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext

/** The secrets that let calendar apps read the upcoming episodes of a user without a login. */
@SingleIn(ServerScope::class)
@Inject
class CalendarFeedDao(
    private val db: DSLContext,
) {
    suspend fun findToken(userId: UserId): String? =
        db
            .selectFrom(CALENDAR_FEED)
            .where(CALENDAR_FEED.USER_ID.eq(userId))
            .awaitFirstOrNull()
            ?.token

    suspend fun findUser(token: String): UserId? =
        db
            .selectFrom(CALENDAR_FEED)
            .where(CALENDAR_FEED.TOKEN.eq(token))
            .awaitFirstOrNull()
            ?.userId

    /** The one that the user had before no longer works. */
    suspend fun save(
        userId: UserId,
        token: String,
    ) {
        db
            .insertInto(CALENDAR_FEED)
            .set(CALENDAR_FEED.USER_ID, userId)
            .set(CALENDAR_FEED.TOKEN, token)
            .onConflict(CALENDAR_FEED.USER_ID)
            .doUpdate()
            .set(CALENDAR_FEED.TOKEN, token)
            .awaitFirstOrNull()
    }

    suspend fun delete(userId: UserId) {
        db.deleteFrom(CALENDAR_FEED).where(CALENDAR_FEED.USER_ID.eq(userId)).awaitFirstOrNull()
    }
}
