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

import anystream.db.tables.references.USER
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.MANAGED_PROFILES_MAX
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

/** The user and all profiles they manage. */
internal fun isInHousehold(userId: UserId): Condition = USER.ID.eq(userId).or(USER.HOUSEHOLD_ID.eq(userId))

internal fun selectHousehold(userId: UserId): Select<Record1<UserId?>> = select(USER.ID).from(USER).where(isInHousehold(userId))

/** Users and the profiles they manage, which are users without a login. */
@SingleIn(ServerScope::class)
@Inject
class HouseholdDao(
    private val db: DSLContext,
) {
    /** The user and the profiles they manage, the oldest is first. */
    suspend fun fetchMembers(ownerId: UserId): List<User> =
        db
            .selectFrom(USER)
            .where(isInHousehold(ownerId))
            .orderBy(USER.HOUSEHOLD_ID.isNotNull, USER.CREATED_AT, USER.ID)
            .awaitInto()

    /** @return null when the owner manages as many as they can, or was deleted. */
    suspend fun insertProfile(
        profile: User,
        access: ContentAccess,
    ): User? {
        val ownerId = checkNotNull(profile.householdId)
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val size = tx.fetchCountAsync(USER, isInHousehold(ownerId))
            if (size !in 1..MANAGED_PROFILES_MAX) return@transactionCoroutine null
            tx.insertUser(profile, setOf(Permission.ViewCollection)).also { tx.saveAccess(it.id, access) }
        }
    }

    /** @param access null leaves it as it is. */
    suspend fun updateProfile(
        userId: UserId,
        name: String,
        avatarColor: AvatarColor?,
        access: ContentAccess?,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isUpdated = tx
                .update(USER)
                .set(USER.DISPLAY_NAME, name)
                .set(USER.AVATAR_COLOR, avatarColor)
                .set(USER.UPDATED_AT, Clock.System.now())
                .where(USER.ID.eq(userId))
                .awaitFirstOrNull() == 1
            if (isUpdated && access != null) tx.saveAccess(userId, access)
        }
    }

    /** @param pinHash null removes the PIN. */
    suspend fun updatePin(
        userId: UserId,
        pinHash: String?,
    ) {
        db
            .update(USER)
            .set(USER.PIN_HASH, pinHash)
            .set(USER.UPDATED_AT, Clock.System.now())
            .where(USER.ID.eq(userId))
            .awaitFirstOrNull()
    }
}
