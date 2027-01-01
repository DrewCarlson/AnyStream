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

import anystream.db.tables.records.UserPermissionRecord
import anystream.db.tables.records.UserRecord
import anystream.db.tables.references.*
import anystream.db.util.*
import anystream.db.util.awaitFirstOrNull
import anystream.di.ServerScope
import anystream.models.*
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import org.jooq.impl.DSL.condition
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.slf4j.LoggerFactory
import kotlin.time.Clock

enum class DeleteUserResult {
    DELETED,
    NOT_FOUND,
    LAST_ADMIN,
}

enum class ChangeUserResult {
    CHANGED,
    NOT_FOUND,
    LAST_ADMIN,
}

@SingleIn(ServerScope::class)
@Inject
class UserDao(
    private val db: DSLContext,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun countUsers(): Int {
        return db.fetchCountAsync(USER)
    }

    suspend fun fetchUser(userId: UserId): User? {
        return db
            .selectFrom(USER)
            .where(USER.ID.eq(userId))
            .awaitFirstOrNullInto()
    }

    suspend fun fetchUserByUsername(username: String): User? {
        return db
            .selectFrom(USER)
            .where(USER.USERNAME.eq(username.lowercase()))
            .awaitFirstOrNullInto()
    }

    suspend fun fetchPermissions(userId: UserId): Set<Permission> {
        return db
            .selectFrom(USER_PERMISSION)
            .where(USER_PERMISSION.USER_ID.eq(userId))
            .awaitInto<UserPermission>()
            .map { it.value }
            .toSet()
    }

    /**
     * What the user can do now with any login. Unlike [fetchPermissions], this includes that the OIDC provider makes a
     * linked account an administrator, see [updateProviderAdmin].
     */
    suspend fun fetchCurrentPermissions(userId: UserId): Set<Permission> {
        val isProviderAdmin = db
            .select(USER_IDENTITY.IS_ADMIN)
            .from(USER_IDENTITY)
            .join(USER)
            .on(USER.ID.eq(USER_IDENTITY.USER_ID))
            .where(USER_IDENTITY.USER_ID.eq(userId))
            .and(USER.PERMISSIONS_MANAGED.isFalse)
            .awaitFirstOrNull()
            ?.value1() == true
        val permissions = fetchPermissions(userId)
        return if (isProviderAdmin) permissions + Permission.Global else permissions
    }

    suspend fun fetchPermissions(): Map<UserId, Set<Permission>> {
        return db
            .selectFrom(USER_PERMISSION)
            .awaitInto<UserPermission>()
            .groupBy({ it.userId }, { it.value })
            .mapValues { (_, permissions) -> permissions.toSet() }
    }

    suspend fun fetchUsers(): List<User> {
        return db.selectFrom(USER).awaitInto()
    }

    suspend fun fetchUsers(ids: List<UserId>): List<User> {
        return db
            .selectFrom(USER)
            .where(USER.ID.`in`(ids))
            .awaitInto()
    }

    suspend fun insertUser(
        user: User,
        permissions: Set<Permission>,
    ): User {
        return db.transactionCoroutine { configuration -> configuration.dsl().insertUser(user, permissions) }
    }

    /** Returns null when the username is taken, the same person could log in twice at the same time. */
    suspend fun insertUserWithIdentity(
        user: User,
        permissions: Set<Permission>,
        issuer: String,
        subject: String,
    ): User? {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.fetchCountAsync(USER, USER.USERNAME.eq(user.username)) > 0) return@transactionCoroutine null
            tx.insertUser(user, permissions).also { tx.insertIdentity(it.id, issuer, subject) }
        }
    }

    /** Returns null when there is a user already, several people could sign up as the first one. */
    suspend fun insertFirstUser(
        user: User,
        permissions: Set<Permission>,
    ): User? {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.fetchCountAsync(USER) == 0) tx.insertUser(user, permissions) else null
        }
    }

    /**
     * Takes one place of the [invite]. Returns null when it has none left, was ended or has expired, or when the username is
     * taken, which leaves the place free.
     */
    suspend fun insertInvitedUser(
        user: User,
        invite: InviteCode,
    ): User? {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val now = Clock.System.now()
            if (tx.fetchCountAsync(USER, USER.USERNAME.eq(user.username)) > 0) return@transactionCoroutine null
            val isInvited = tx
                .update(INVITE_CODE)
                .set(INVITE_CODE.USE_COUNT, INVITE_CODE.USE_COUNT.plus(1))
                .where(INVITE_CODE.SECRET.eq(invite.secret))
                .and(hasPlace())
                .and(INVITE_CODE.EXPIRES_AT.isNull.or(INVITE_CODE.EXPIRES_AT.gt(now)))
                .awaitFirstOrNull() == 1
            if (!isInvited) return@transactionCoroutine null
            tx.insertUser(user, invite.permissions).also {
                tx.saveAccess(it.id, invite.access ?: ContentAccess.All)
                tx
                    .insertInto(INVITE_USE)
                    .set(INVITE_USE.SECRET, invite.secret)
                    .set(INVITE_USE.USER_ID, it.id)
                    .set(INVITE_USE.USED_AT, now)
                    .awaitFirstOrNull()
            }
        }
    }

    suspend fun updateDisplayName(
        userId: UserId,
        displayName: String,
    ): Boolean {
        return db
            .update(USER)
            .set(USER.DISPLAY_NAME, displayName)
            .set(USER.UPDATED_AT, Clock.System.now())
            .where(USER.ID.eq(userId))
            .awaitFirstOrNull() == 1
    }

    suspend fun updateAuthSource(
        userId: UserId,
        authSource: AuthSource,
    ): Boolean {
        return db
            .update(USER)
            .set(USER.AUTH_SOURCE, authSource)
            .set(USER.UPDATED_AT, Clock.System.now())
            .where(USER.ID.eq(userId))
            .awaitFirstOrNull() == 1
    }

    /**
     * Also deletes the user's sessions, except [keepSession].
     * Changes nothing when the password is no longer the one of [currentHash].
     */
    suspend fun updatePassword(
        userId: UserId,
        displayName: String,
        currentHash: String,
        newHash: String,
        keepSession: SessionId?,
    ): Boolean {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isUpdated = tx
                .update(USER)
                .set(USER.DISPLAY_NAME, displayName)
                .set(USER.PASSWORD_HASH, newHash)
                .set(USER.UPDATED_AT, Clock.System.now())
                .where(USER.ID.eq(userId))
                .and(USER.PASSWORD_HASH.eq(currentHash))
                .awaitFirstOrNull() == 1
            if (isUpdated) tx.endLogins(userId, keepSession)
            isUpdated
        }
    }

    /** Also deletes the user's sessions. Returns false when there is no user with a password. */
    suspend fun replacePassword(
        userId: UserId,
        newHash: String,
    ): Boolean {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isUpdated = tx
                .update(USER)
                .set(USER.PASSWORD_HASH, newHash)
                .set(USER.UPDATED_AT, Clock.System.now())
                .where(USER.ID.eq(userId))
                .and(USER.AUTH_SOURCE.ne(AuthSource.OIDC))
                .awaitFirstOrNull() == 1
            if (isUpdated) tx.endLogins(userId)
            isUpdated
        }
    }

    suspend fun fetchUserByIdentity(
        issuer: String,
        subject: String,
    ): User? {
        return db
            .select(USER.asterisk())
            .from(USER)
            .join(USER_IDENTITY)
            .on(USER_IDENTITY.USER_ID.eq(USER.ID))
            .where(USER_IDENTITY.ISSUER.eq(issuer))
            .and(USER_IDENTITY.SUBJECT.eq(subject))
            .awaitFirstOrNullInto()
    }

    suspend fun hasIdentity(userId: UserId): Boolean {
        return db.fetchCountAsync(USER_IDENTITY, USER_IDENTITY.USER_ID.eq(userId)) > 0
    }

    suspend fun insertIdentity(
        userId: UserId,
        issuer: String,
        subject: String,
    ) = db.insertIdentity(userId, issuer, subject)

    private suspend fun DSLContext.insertIdentity(
        userId: UserId,
        issuer: String,
        subject: String,
    ) {
        insertInto(USER_IDENTITY)
            .set(USER_IDENTITY.USER_ID, userId)
            .set(USER_IDENTITY.ISSUER, issuer)
            .set(USER_IDENTITY.SUBJECT, subject)
            .set(USER_IDENTITY.CREATED_AT, Clock.System.now())
            // By another login at the same time.
            .onConflictDoNothing()
            .awaitFirstOrNull()
    }

    /**
     * For linked accounts, whose permissions of the provider are only in the sessions. When they are no administrator
     * any more, this ends the sessions in which they are one, and deletes their invites.
     *
     * @return whether anything ended.
     */
    suspend fun updateProviderAdmin(
        userId: UserId,
        isAdmin: Boolean,
    ): Boolean {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val wasAdmin = tx
                .select(USER_IDENTITY.IS_ADMIN)
                .from(USER_IDENTITY)
                .where(USER_IDENTITY.USER_ID.eq(userId))
                .awaitFirstOrNull()
                ?.value1()
            if (wasAdmin == isAdmin) return@transactionCoroutine false
            tx
                .update(USER_IDENTITY)
                .set(USER_IDENTITY.IS_ADMIN, isAdmin)
                .where(USER_IDENTITY.USER_ID.eq(userId))
                .awaitFirstOrNull()
            if (isAdmin) return@transactionCoroutine false
            tx.refuseUnfinishedLogins(userId)
            tx
                .deleteFrom(SESSION)
                .where(isSessionOf(userId))
                .and(SESSION.DATA.contains("\"${Permission.Global.serializer().descriptor.serialName}\""))
                .awaitFirstOrNull()
            tx.deleteInvites(userId)
            true
        }
    }

    /** Also deletes the user's sessions, which carry a copy of their permissions, and the invites of a former administrator. */
    suspend fun replacePermissions(
        userId: UserId,
        permissions: Set<Permission>,
    ) {
        db.transactionCoroutine { configuration -> configuration.dsl().replacePermissions(userId, permissions) }
    }

    private suspend fun DSLContext.replacePermissions(
        userId: UserId,
        permissions: Set<Permission>,
    ) {
        deleteFrom(USER_PERMISSION)
            .where(USER_PERMISSION.USER_ID.eq(userId))
            .awaitFirstOrNull()
        batchInsert(permissions.map { UserPermissionRecord(userId, it) }).execute()
        endLogins(userId)
        // Otherwise they could become one again.
        if (Permission.Global !in permissions) deleteInvites(userId)
    }

    /** Like [replacePermissions] by an administrator, who takes over the decision from the OIDC provider. */
    suspend fun managePermissions(
        userId: UserId,
        permissions: Set<Permission>,
        isOidcEnabled: Boolean,
    ): ChangeUserResult {
        return changeUser(userId, isOidcEnabled, takesAdmin = Permission.Global !in permissions) {
            replacePermissions(userId, permissions)
            update(USER)
                .set(USER.PERMISSIONS_MANAGED, true)
                .set(USER.UPDATED_AT, Clock.System.now())
                .where(USER.ID.eq(userId))
                .awaitFirstOrNull()
        }
    }

    /** Disabling also deletes the user's sessions and invites. */
    suspend fun updateDisabled(
        userId: UserId,
        isDisabled: Boolean,
        isOidcEnabled: Boolean,
    ): ChangeUserResult {
        return changeUser(userId, isOidcEnabled, takesAdmin = isDisabled) {
            update(USER)
                .set(USER.DISABLED, isDisabled)
                .set(USER.UPDATED_AT, Clock.System.now())
                .where(USER.ID.eq(userId))
                .awaitFirstOrNull()
            if (isDisabled) {
                endLogins(userId)
                deleteInvites(userId)
            }
        }
    }

    private suspend fun changeUser(
        userId: UserId,
        isOidcEnabled: Boolean,
        takesAdmin: Boolean,
        change: suspend DSLContext.() -> Unit,
    ): ChangeUserResult {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            when {
                tx.fetchCountAsync(USER, USER.ID.eq(userId)) == 0 -> {
                    ChangeUserResult.NOT_FOUND
                }

                takesAdmin && tx.isLastAdmin(userId, isOidcEnabled) -> {
                    ChangeUserResult.LAST_ADMIN
                }

                else -> {
                    tx.change()
                    ChangeUserResult.CHANGED
                }
            }
        }
    }

    private suspend fun DSLContext.deleteInvites(userId: UserId) {
        deleteFrom(INVITE_CODE)
            .where(INVITE_CODE.CREATED_BY_USER_ID.eq(userId))
            .awaitFirstOrNull()
    }

    /**
     * Whether [userId] is an administrator and no other one could manage the server.
     * Users without a password can only log in when [isOidcEnabled].
     */
    private suspend fun DSLContext.isLastAdmin(
        userId: UserId,
        isOidcEnabled: Boolean,
    ): Boolean {
        val (user, others) = select(USER.asterisk())
            .from(USER)
            .join(USER_PERMISSION)
            .on(USER_PERMISSION.USER_ID.eq(USER.ID))
            .where(USER_PERMISSION.VALUE.eq(Permission.Global))
            .awaitInto<User>()
            .partition { it.id == userId }
        return user.isNotEmpty() && others.none { it.disabled != true && (isOidcEnabled || it.authSource != AuthSource.OIDC) }
    }

    /** Others watch the shared channels of the user, so another administrator gets them and the playlists they are made of. */
    private suspend fun DSLContext.passOnChannels(userId: UserId) {
        val administrator = select(USER.ID)
            .from(USER)
            .join(USER_PERMISSION)
            .on(USER_PERMISSION.USER_ID.eq(USER.ID))
            .where(USER_PERMISSION.VALUE.eq(Permission.Global), USER.DISABLED.isFalse, USER.ID.ne(userId))
            .orderBy(USER.ID)
            .limit(1)
            .awaitFirstOrNull()
            ?.value1() ?: return
        val isShared = condition(
            "(json_extract({0}, '$.shared') = 1 OR json_array_length({0}, '$.viewers') > 0)",
            TV_CHANNEL.DEFINITION,
        )
        val isUsed = condition("instr({0}, 'playlist:' || {1}) > 0", TV_CHANNEL.DEFINITION, USER_LIST.ID)
        val playlists = select(USER_LIST.ID)
            .from(USER_LIST)
            .where(
                USER_LIST.USER_ID.eq(userId),
                USER_LIST.NAME.isNotNull,
                exists(selectOne().from(TV_CHANNEL).where(TV_CHANNEL.OWNER.eq(userId.value), isShared, isUsed)),
            ).awaitInto<UserListId>()
        // Nobody shares a playlist with themselves.
        deleteFrom(USER_LIST_SHARE)
            .where(USER_LIST_SHARE.LIST_ID.`in`(playlists), USER_LIST_SHARE.USER_ID.eq(administrator))
            .awaitFirstOrNull()
        update(USER_LIST)
            .set(USER_LIST.USER_ID, administrator)
            .where(USER_LIST.ID.`in`(playlists))
            .awaitFirstOrNull()
        update(TV_CHANNEL)
            .set(TV_CHANNEL.OWNER, administrator.value)
            .where(TV_CHANNEL.OWNER.eq(userId.value), isShared)
            .awaitFirstOrNull()
    }

    /** Refuses to delete the last administrator, see [isLastAdmin]. */
    suspend fun deleteUser(
        userId: UserId,
        isOidcEnabled: Boolean = true,
    ): DeleteUserResult {
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.isLastAdmin(userId, isOidcEnabled)) return@transactionCoroutine DeleteUserResult.LAST_ADMIN
            // Nothing starts anymore for what they or their profiles have requested.
            val requests = tx
                .select(MEDIA_REQUEST.ID)
                .from(MEDIA_REQUEST)
                .where(MEDIA_REQUEST.USER_ID.`in`(selectHousehold(userId)))
                .awaitInto<Int>()
            tx.endGrants(requests)
            tx.leaveSearches(requests.toSet(), Clock.System.now())
            // It still counts for the limit of whoever manages the profile, as a new one could be added at once.
            tx
                .insertInto(DELETED_PROFILE_REQUEST, DELETED_PROFILE_REQUEST.USER_ID, DELETED_PROFILE_REQUEST.CREATED_AT)
                .select(
                    select(USER.HOUSEHOLD_ID, MEDIA_REQUEST.CREATED_AT)
                        .from(MEDIA_REQUEST)
                        .join(USER)
                        .on(USER.ID.eq(MEDIA_REQUEST.USER_ID))
                        .where(USER.ID.eq(userId), USER.HOUSEHOLD_ID.isNotNull),
                ).awaitFirstOrNull()
            tx.passOnChannels(userId)
            // Accounts of their household only lose it.
            tx.deleteFrom(SESSION).where(isStartedBy(userId)).awaitFirstOrNull()
            // The profiles they manage, their sessions, permissions and invites reference them.
            val isDeleted = tx
                .deleteFrom(USER)
                .where(USER.ID.eq(userId))
                .awaitFirstOrNull() == 1
            if (isDeleted) DeleteUserResult.DELETED else DeleteUserResult.NOT_FOUND
        }
    }
}

/** Has to run in a transaction. */
internal suspend fun DSLContext.insertUser(
    user: User,
    permissions: Set<Permission>,
): User {
    val newUser: User = newRecordAsync(
        USER,
        UserRecord(user.copy(disabled = false, permissionsManaged = false, loginVersion = 0)),
    )
    batchInsert(permissions.map { UserPermissionRecord(newUser.id, it) }).execute()
    return newUser
}
