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
import anystream.db.tables.references.USER_IDENTITY
import anystream.db.tables.references.USER_PERMISSION
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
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
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import kotlin.time.Clock

/** The user and all profiles they manage, but not the accounts in [isMember]. */
internal fun isInHousehold(userId: UserId): Condition = USER.ID.eq(userId).or(USER.HOUSEHOLD_ID.eq(userId))

internal fun selectHousehold(userId: UserId): Select<Record1<UserId?>> = select(USER.ID).from(USER).where(isInHousehold(userId))

/** Everyone in the household of the user, with the accounts that were added to it. They sign in and are limited by themselves. */
internal fun isMember(ownerId: UserId): Condition = isInHousehold(ownerId).or(USER.JOINED_HOUSEHOLD_ID.eq(ownerId))

enum class AddAccountResult {
    ADDED,

    /** Or one of them has changed meanwhile. */
    NOT_FOUND,
    TOO_MANY_PROFILES,
    IN_HOUSEHOLD,

    /** The account has a household of its own. */
    HAS_PROFILES,
}

internal suspend fun DSLContext.fetchUser(userId: UserId): User? = selectFrom(USER).where(USER.ID.eq(userId)).awaitFirstOrNullInto()

/**
 * Whether others may only switch to the user with a PIN, because the user can do more than watch. Includes administrators of the
 * OIDC provider, see [UserDao.fetchCurrentPermissions].
 */
internal suspend fun DSLContext.needsPin(userId: UserId): Boolean {
    val canManage = exists(
        selectOne()
            .from(USER_PERMISSION)
            .where(USER_PERMISSION.USER_ID.eq(userId), USER_PERMISSION.VALUE.ne(Permission.ViewCollection)),
    )
    val isProviderAdmin = USER.PERMISSIONS_MANAGED.isFalse.and(
        exists(selectOne().from(USER_IDENTITY).where(USER_IDENTITY.USER_ID.eq(userId), USER_IDENTITY.IS_ADMIN.isTrue)),
    )
    return fetchCountAsync(USER, USER.ID.eq(userId).and(canManage.or(isProviderAdmin))) > 0
}

internal suspend fun DSLContext.setMissingPin(
    userId: UserId,
    pinHash: String,
) {
    update(USER)
        .set(USER.PIN_HASH, pinHash)
        .set(USER.UPDATED_AT, Clock.System.now())
        .where(USER.ID.eq(userId), USER.PIN_HASH.isNull)
        .awaitFirstOrNull()
}

/** The person who uses the account has to agree before. Also ends all open requests from and to it. */
internal suspend fun DSLContext.addToHousehold(
    ownerId: UserId,
    accountId: UserId,
    ownerPinHash: String?,
    accountPinHash: String?,
): AddAccountResult {
    val owner = fetchUser(ownerId)
    val account = fetchUser(accountId)
    return when {
        owner == null || owner.householdId != null || owner.joinedHouseholdId != null -> {
            AddAccountResult.NOT_FOUND
        }

        account == null || account.disabled == true -> {
            AddAccountResult.NOT_FOUND
        }

        account.id == ownerId || account.householdId != null || account.joinedHouseholdId != null -> {
            AddAccountResult.IN_HOUSEHOLD
        }

        fetchCountAsync(USER, isMember(account.id)) > 1 -> {
            AddAccountResult.HAS_PROFILES
        }

        fetchCountAsync(USER, isMember(ownerId)) > MANAGED_PROFILES_MAX -> {
            AddAccountResult.TOO_MANY_PROFILES
        }

        else -> {
            if (ownerPinHash != null) setMissingPin(ownerId, ownerPinHash)
            if (accountPinHash != null) setMissingPin(account.id, accountPinHash)
            update(USER)
                .set(USER.JOINED_HOUSEHOLD_ID, ownerId)
                .where(USER.ID.eq(account.id))
                .awaitFirstOrNull()
            endHouseholdRequests(account.id)
            AddAccountResult.ADDED
        }
    }
}

/** Users, the profiles they manage, which are users without a login, and the accounts they share their devices with. */
@SingleIn(ServerScope::class)
@Inject
class HouseholdDao(
    private val db: DSLContext,
) {
    /** The user, and then everyone else in their household with the oldest first. */
    suspend fun fetchMembers(ownerId: UserId): List<User> =
        db
            .selectFrom(USER)
            .where(isMember(ownerId))
            .orderBy(USER.ID.ne(ownerId), USER.CREATED_AT, USER.ID)
            .awaitInto()

    /**
     * @param ownerPinHash for an owner who has no PIN.
     * @return null when the owner has as many as they can, or was deleted.
     */
    suspend fun insertProfile(
        profile: User,
        access: ContentAccess,
        ownerPinHash: String? = null,
    ): User? {
        val ownerId = checkNotNull(profile.householdId)
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val size = tx.fetchCountAsync(USER, isMember(ownerId))
            if (size !in 1..MANAGED_PROFILES_MAX) return@transactionCoroutine null
            if (ownerPinHash != null) tx.setMissingPin(ownerId, ownerPinHash)
            tx.insertUser(profile, setOf(Permission.ViewCollection)).also { tx.saveAccess(it.id, access) }
        }
    }

    /**
     * @param account as it was when they proved who they are.
     * @param ownerPinHash for an owner who has no PIN, like [accountPinHash] for the account.
     */
    suspend fun addAccount(
        ownerId: UserId,
        account: User,
        ownerPinHash: String?,
        accountPinHash: String?,
    ): AddAccountResult =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isCurrent = tx.fetchUser(account.id)?.loginVersion == account.loginVersion
            if (isCurrent) tx.addToHousehold(ownerId, account.id, ownerPinHash, accountPinHash) else AddAccountResult.NOT_FOUND
        }

    /**
     * Also ends the sessions of the account on devices where the owner signed in, and refuses those that are being created.
     * Nothing else of it is deleted.
     */
    suspend fun removeAccount(
        ownerId: UserId,
        accountId: UserId,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isRemoved = tx
                .update(USER)
                .setNull(USER.JOINED_HOUSEHOLD_ID)
                .set(USER.LOGIN_VERSION, USER.LOGIN_VERSION.plus(1))
                .where(USER.ID.eq(accountId), USER.JOINED_HOUSEHOLD_ID.eq(ownerId))
                .awaitFirstOrNull() == 1
            if (isRemoved) tx.deleteFrom(SESSION).where(SESSION.USER_ID.eq(accountId), isStartedBy(ownerId)).awaitFirstOrNull()
            isRemoved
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

    /** Whether the user can't share their device or join a household without a PIN. */
    suspend fun needsPin(userId: UserId): Boolean = db.needsPin(userId)

    suspend fun updatePin(
        userId: UserId,
        pinHash: String,
    ) {
        db
            .update(USER)
            .set(USER.PIN_HASH, pinHash)
            .set(USER.UPDATED_AT, Clock.System.now())
            .where(USER.ID.eq(userId))
            .awaitFirstOrNull()
    }

    /**
     * @return false when it stays, because others in the household could switch to a user who can do more than watch.
     */
    suspend fun removePin(userId: UserId): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val user = tx.fetchUser(userId) ?: return@transactionCoroutine false
            val isShared = user.joinedHouseholdId != null || tx.fetchCountAsync(USER, isMember(userId)) > 1
            if (isShared && tx.needsPin(userId)) return@transactionCoroutine false
            tx
                .update(USER)
                .setNull(USER.PIN_HASH)
                .set(USER.UPDATED_AT, Clock.System.now())
                .where(USER.ID.eq(userId))
                .awaitFirstOrNull() == 1
        }
}
