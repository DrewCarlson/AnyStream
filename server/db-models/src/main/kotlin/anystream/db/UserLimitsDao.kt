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

import anystream.db.tables.records.UserLimitsRecord
import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_LIMITS
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.UserId
import anystream.models.UserStreamLimits
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine

/** How much users can stream, see [UserStreamLimits]. */
@SingleIn(ServerScope::class)
@Inject
class UserLimitsDao(
    private val db: DSLContext,
) {
    /** The user who manages the profile [userId], whose limits apply to it. Everyone else has their own. */
    suspend fun fetchAccountId(userId: UserId): UserId =
        db
            .select(USER.HOUSEHOLD_ID)
            .from(USER)
            .where(USER.ID.eq(userId))
            .awaitFirstOrNull()
            ?.value1() ?: userId

    suspend fun fetch(userId: UserId): UserStreamLimits =
        db
            .selectFrom(USER_LIMITS)
            .where(USER_LIMITS.USER_ID.eq(userId))
            .awaitFirstOrNull()
            ?.toLimits() ?: UserStreamLimits()

    /** Of all users who have any. */
    suspend fun fetchAll(): Map<UserId, UserStreamLimits> =
        db
            .selectFrom(USER_LIMITS)
            .fetchAsync()
            .await()
            .associate { it.userId to it.toLimits() }

    /** @return false when there is no such user, or when it is a managed profile, see [fetchAccountId]. */
    suspend fun save(
        userId: UserId,
        limits: UserStreamLimits,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isKnown = tx.fetchCountAsync(USER, USER.ID.eq(userId).and(USER.HOUSEHOLD_ID.isNull)) > 0
            if (isKnown) {
                tx.deleteFrom(USER_LIMITS).where(USER_LIMITS.USER_ID.eq(userId)).awaitFirstOrNull()
                if (limits.isLimited) {
                    tx
                        .insertInto(USER_LIMITS)
                        .set(USER_LIMITS.USER_ID, userId)
                        .set(USER_LIMITS.MAX_STREAMS, limits.maxStreams)
                        .set(USER_LIMITS.MAX_BITRATE, limits.maxBitrate)
                        .set(USER_LIMITS.ALLOWS_ENCODING, limits.allowsEncoding)
                        .awaitFirstOrNull()
                }
            }
            isKnown
        }

    private fun UserLimitsRecord.toLimits() = UserStreamLimits(maxStreams, maxBitrate, allowsEncoding)
}
