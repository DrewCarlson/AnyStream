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

import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_ACCESS
import anystream.db.tables.references.USER_LIBRARY
import anystream.db.tables.references.USER_PERMISSION
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.PERMISSIONS_TO_SEE_EVERYTHING
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.canSeeEverything
import anystream.models.intersection
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.impl.DSL.`val`
import org.jooq.kotlin.coroutines.transactionCoroutine

/** What users can see, see [ContentAccess]. */
@SingleIn(ServerScope::class)
@Inject
class UserAccessDao(
    private val db: DSLContext,
) {
    /** What applies to a user who signed in with [permissions]. Profiles don't see more than the user who manages them. */
    suspend fun findAccess(
        userId: UserId,
        permissions: Set<Permission>,
    ): ContentAccess {
        if (permissions.canSeeEverything) return ContentAccess.All
        val limitedOwner = select(USER.HOUSEHOLD_ID).from(USER).where(USER.ID.eq(userId)).andNot(seesEverything(USER.HOUSEHOLD_ID))
        return fetchLimits(USER_ACCESS.USER_ID.eq(userId).or(USER_ACCESS.USER_ID.`in`(limitedOwner))).values.intersection()
    }

    private fun seesEverything(userId: Field<out UserId?>): Condition =
        exists(
            selectOne()
                .from(USER_PERMISSION)
                .where(USER_PERMISSION.USER_ID.eq(userId.coerce(USER.ID)), USER_PERMISSION.VALUE.`in`(PERMISSIONS_TO_SEE_EVERYTHING)),
        )

    /** What was chosen for the user, also while their permissions make it irrelevant. */
    suspend fun fetchLimits(userId: UserId): ContentAccess = fetchLimits(USER_ACCESS.USER_ID.eq(userId))[userId] ?: ContentAccess.All

    /** Of all users who have any. */
    suspend fun fetchLimits(): Map<UserId, ContentAccess> = fetchLimits(noCondition())

    private suspend fun fetchLimits(condition: Condition): Map<UserId, ContentAccess> =
        db
            .select(USER_ACCESS, USER_LIBRARY.LIBRARY_ID)
            .from(USER_ACCESS)
            .leftJoin(USER_LIBRARY)
            .on(USER_LIBRARY.USER_ID.eq(USER_ACCESS.USER_ID))
            .where(condition)
            .fetchAsync()
            .await()
            .groupBy({ (access) -> access }, { (_, libraryId) -> libraryId })
            .map { (access, libraryIds) ->
                access.userId to ContentAccess(
                    libraryIds = if (access.allLibraries) null else libraryIds.filterNotNull().toSet(),
                    maxAge = access.maxAge,
                    allowsUnrated = access.allowsUnrated,
                )
            }.toMap()

    /**
     * What every user can see at least, for requests that don't tell who sent them. Managed profiles don't count,
     * otherwise every user could hide pictures from the others.
     */
    suspend fun findCommonAccess(): ContentAccess {
        val limitedUsers = select(USER.ID)
            .from(USER)
            .where(USER.DISABLED.isFalse, USER.HOUSEHOLD_ID.isNull)
            .andNot(seesEverything(USER.ID))
        return fetchLimits(USER_ACCESS.USER_ID.`in`(limitedUsers)).values.intersection()
    }

    /** @return false when there is no such user. */
    suspend fun save(
        userId: UserId,
        access: ContentAccess,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isKnown = tx.fetchCountAsync(USER, USER.ID.eq(userId)) > 0
            if (isKnown) tx.saveAccess(userId, access)
            isKnown
        }
}

/** Has to run in a transaction. Libraries that no longer exist are left out. */
internal suspend fun DSLContext.saveAccess(
    userId: UserId,
    access: ContentAccess,
) {
    deleteFrom(USER_ACCESS).where(USER_ACCESS.USER_ID.eq(userId)).awaitFirstOrNull()
    if (!access.isLimited) return
    insertInto(USER_ACCESS)
        .set(USER_ACCESS.USER_ID, userId)
        .set(USER_ACCESS.MAX_AGE, access.maxAge)
        .set(USER_ACCESS.ALLOWS_UNRATED, access.allowsUnrated)
        .set(USER_ACCESS.ALL_LIBRARIES, access.libraryIds == null)
        .awaitFirstOrNull()
    insertInto(USER_LIBRARY, USER_LIBRARY.USER_ID, USER_LIBRARY.LIBRARY_ID)
        .select(select(`val`(userId, USER_LIBRARY.USER_ID), LIBRARY.ID).from(LIBRARY).where(LIBRARY.ID.`in`(access.libraryIds.orEmpty())))
        .awaitFirstOrNull()
}

/**
 * For addresses with a secret that replaces the login. Null when the user can't log in and watch anymore. A profile can't
 * be used without the account that it belongs to.
 */
suspend fun UserAccessDao.findCurrentAccess(
    userId: UserId,
    userDao: UserDao,
): ContentAccess? {
    val user = userDao.fetchUser(userId)?.takeIf { it.disabled != true } ?: return null
    val ownerId = user.householdId
    if (ownerId != null && findCurrentAccess(ownerId, userDao) == null) return null
    val permissions = userDao.fetchCurrentPermissions(userId)
    if (!Permission.check(Permission.ViewCollection, permissions)) return null
    return findAccess(userId, permissions)
}
