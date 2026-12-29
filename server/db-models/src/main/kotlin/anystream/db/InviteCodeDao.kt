/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.tables.records.InviteCodeRecord
import anystream.db.tables.references.INVITE_CODE
import anystream.db.tables.references.INVITE_USE
import anystream.db.tables.references.USER
import anystream.db.util.*
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.InviteCode
import anystream.models.Permission
import anystream.models.User
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.value
import org.jooq.kotlin.coroutines.transactionCoroutine
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Instant

@SingleIn(ServerScope::class)
@Inject
class InviteCodeDao(
    private val db: DSLContext,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun fetchInviteCode(secret: String): InviteCode? {
        return db
            .selectFrom(INVITE_CODE)
            .where(INVITE_CODE.SECRET.eq(secret))
            .awaitFirstOrNullInto()
    }

    /** @param includesPast also those that were used up or ended. */
    suspend fun fetchInviteCodes(
        byUserId: UserId? = null,
        includesPast: Boolean = false,
    ): List<InviteCode> {
        return db
            .selectFrom(INVITE_CODE)
            .where(createdBy(byUserId))
            .and(if (includesPast) noCondition() else hasPlace())
            .awaitInto()
    }

    /** Who still has the account they created with an invite, by its secret and with the first one first. */
    suspend fun fetchUses(): Map<String, List<Pair<User, Instant>>> {
        return db
            .select(INVITE_USE.SECRET, INVITE_USE.USED_AT, *USER.fields())
            .from(INVITE_USE)
            .join(USER)
            .on(USER.ID.eq(INVITE_USE.USER_ID))
            .orderBy(INVITE_USE.USED_AT, USER.ID)
            .fetchAsync()
            .await()
            .groupBy({ checkNotNull(it.get(INVITE_USE.SECRET)) }) {
                it.into(USER).intoType<User>() to checkNotNull(it.get(INVITE_USE.USED_AT))
            }
    }

    /** @param maxUses null for any number of accounts. */
    suspend fun createInviteCode(
        secret: String,
        permissions: Set<Permission>,
        access: ContentAccess,
        userId: UserId,
        expiresAt: Instant? = null,
        name: String? = null,
        maxUses: Int? = 1,
    ): InviteCode? {
        val record = InviteCodeRecord(
            secret = secret,
            permissions = permissions,
            createdByUserId = userId,
            expiresAt = expiresAt,
            access = access.takeIf { it.isLimited },
            name = name,
            maxUses = maxUses,
            useCount = 0,
            createdAt = Clock.System.now(),
        )
        val inserted = db
            .insertInto(INVITE_CODE)
            .set(record)
            .awaitFirstOrNull() == 1

        return if (inserted) record.intoType() else null
    }

    /** Nobody can use its link any more. It is only kept when somebody has. */
    suspend fun endInviteCode(
        secret: String,
        byUserId: UserId?,
    ): Boolean {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isDeleted = tx
                .deleteFrom(INVITE_CODE)
                .where(INVITE_CODE.SECRET.eq(secret), INVITE_CODE.USE_COUNT.eq(0))
                .and(createdBy(byUserId))
                .awaitFirst() == 1
            isDeleted || tx
                .update(INVITE_CODE)
                .set(INVITE_CODE.ENDED_AT, coalesce(INVITE_CODE.ENDED_AT, value(Clock.System.now(), INVITE_CODE.ENDED_AT)))
                .where(INVITE_CODE.SECRET.eq(secret))
                .and(createdBy(byUserId))
                .awaitFirst() == 1
        }
    }

    suspend fun deleteInviteCode(
        secret: String,
        byUserId: UserId?,
    ): Boolean {
        return db
            .deleteFrom(INVITE_CODE)
            .where(INVITE_CODE.SECRET.eq(secret))
            .and(createdBy(byUserId))
            .awaitFirst() == 1
    }

    private fun createdBy(userId: UserId?): Condition = if (userId == null) noCondition() else INVITE_CODE.CREATED_BY_USER_ID.eq(userId)
}

/** Whether it wasn't used up or ended. It can have expired. */
internal fun hasPlace(): Condition =
    INVITE_CODE.ENDED_AT.isNull.and(INVITE_CODE.MAX_USES.isNull.or(INVITE_CODE.USE_COUNT.lt(INVITE_CODE.MAX_USES)))
