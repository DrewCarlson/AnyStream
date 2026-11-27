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
package anystream.service.user

import anystream.data.UserLogin
import anystream.data.UserSession
import anystream.db.DeleteUserResult
import anystream.db.HouseholdDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.SessionId
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.SwitchProfileResponse
import anystream.models.toPublic
import anystream.util.ClientDevice
import anystream.util.ObjectId
import anystream.util.SqlSessionStorage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration

private val PROFILE_PERMISSIONS = setOf(Permission.ViewCollection)

sealed class SwitchProfileResult {
    class Switched(
        val response: SwitchProfileResponse,
    ) : SwitchProfileResult()

    /** Also when the session has ended meanwhile. */
    data object NotFound : SwitchProfileResult()

    data object WrongPin : SwitchProfileResult()

    /** Who can manage the server needs a PIN before others can switch to them. */
    data object PinRequired : SwitchProfileResult()

    class TooManyAttempts(
        val wait: Duration,
    ) : SwitchProfileResult()
}

/**
 * A household is a user who signs in and the profiles they manage. Everyone in it can switch to the others on a device
 * where one of them is signed in.
 */
@SingleIn(ServerScope::class)
@Inject
class HouseholdService(
    private val householdDao: HouseholdDao,
    private val userDao: UserDao,
    private val userAccessDao: UserAccessDao,
    private val sessionStorage: SqlSessionStorage,
    private val loginThrottle: LoginThrottle,
) {
    /** Everyone who [session] can switch to, and who uses it now. */
    suspend fun fetchProfiles(session: UserSession): List<Profile> {
        val user = userDao.fetchUser(session.userId) ?: return emptyList()
        val isOwner = user.householdId == null
        return householdDao
            .fetchMembers(user.householdId ?: user.id)
            .filter { it.disabled != true }
            .map { if (isOwner && it.householdId != null) managedProfile(it) else Profile(it.toPublic(), hasPin = it.pinHash != null) }
    }

    private suspend fun managedProfile(user: User): Profile =
        Profile(
            user = user.toPublic(),
            hasPin = user.pinHash != null,
            access = userAccessDao.findAccess(user.id, PROFILE_PERMISSIONS),
            limits = userAccessDao.fetchLimits(user.id),
        )

    /** @return the user that [session] can change: themself and the profiles they manage, but nobody from a managed profile. */
    suspend fun findManaged(
        session: UserSession,
        userId: UserId,
    ): User? = userDao.fetchUser(userId)?.takeIf { userDao.fetchUser(session.userId)?.manages(it) == true }

    private fun User.manages(user: User): Boolean = householdId == null && (user.id == id || user.householdId == id)

    /** @return null when the user of [session] can't manage another one. */
    suspend fun createProfile(
        session: UserSession,
        body: ProfileBody,
    ): Profile? {
        val owner = userDao.fetchUser(session.userId)?.takeIf { it.householdId == null } ?: return null
        val now = Clock.System.now()
        val id = UserId(ObjectId.next())
        val profile = User(
            id = id,
            // Too long to log in with it, so it never takes the name of someone else.
            username = id.value,
            displayName = body.name,
            passwordHash = null,
            createdAt = now,
            updatedAt = now,
            authSource = AuthSource.MANAGED,
            householdId = owner.id,
            avatarColor = body.avatarColor,
        )
        return householdDao.insertProfile(profile, body.access ?: ContentAccess.All)?.let { managedProfile(it) }
    }

    suspend fun updateProfile(
        profile: User,
        body: ProfileBody,
    ) = householdDao.updateProfile(profile.id, body.name, body.avatarColor, body.access.takeIf { profile.householdId != null })

    suspend fun updatePin(
        profile: User,
        pin: String?,
    ) = householdDao.updatePin(profile.id, pin?.let { withContext(Dispatchers.Default) { hashSecret(it) } })

    /** Deletes a managed profile with everything it has watched, and signs out the devices that use it. */
    suspend fun deleteProfile(profile: User): Boolean {
        check(profile.householdId != null)
        val isDeleted = userDao.deleteUser(profile.id) == DeleteUserResult.DELETED
        if (isDeleted) sessionStorage.notifyEnded()
        return isDeleted
    }

    /** Replaces the session [sessionId] with one of [userId], who is in the same household. */
    suspend fun switchProfile(
        sessionId: SessionId,
        session: UserSession,
        userId: UserId,
        pin: String?,
        device: ClientDevice?,
    ): SwitchProfileResult {
        val current = userDao.fetchUser(session.userId) ?: return SwitchProfileResult.NotFound
        val ownerId = current.householdId ?: current.id
        val target = userDao
            .fetchUser(userId)
            ?.takeIf { it.id == ownerId || it.householdId == ownerId }
            ?.takeIf { it.disabled != true }
            ?: return SwitchProfileResult.NotFound

        val ownerPermissions = session.ownerPermissions ?: session.permissions
        val pinHash = target.pinHash
        if (pinHash != null) {
            if (pin == null) return SwitchProfileResult.WrongPin
            loginThrottle.startPin(target.id)?.let { return SwitchProfileResult.TooManyAttempts(it) }
            if (!withContext(Dispatchers.Default) { isSecretOf(pin, pinHash) }) return SwitchProfileResult.WrongPin
            loginThrottle.succeedPin(target.id)
        } else if (target.id == ownerId && current.id != ownerId && (ownerPermissions - Permission.ViewCollection).isNotEmpty()) {
            return SwitchProfileResult.PinRequired
        }

        val login = if (target.id == ownerId) {
            UserLogin(target, ownerPermissions)
        } else {
            UserLogin(target, PROFILE_PERMISSIONS, ownerPermissions)
        }
        val token = sessionStorage.replace(sessionId, login, device) ?: return SwitchProfileResult.NotFound
        return SwitchProfileResult.Switched(SwitchProfileResponse(token.value, target.toPublic(), login.permissions))
    }
}
