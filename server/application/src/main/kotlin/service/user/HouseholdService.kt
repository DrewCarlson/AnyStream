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
import anystream.db.AddAccountResult
import anystream.db.DeleteUserResult
import anystream.db.HouseholdDao
import anystream.db.HouseholdRequestDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.SessionId
import anystream.models.User
import anystream.models.UserId
import anystream.models.api.AddAccountBody
import anystream.models.api.CreateSessionBody
import anystream.models.api.HouseholdError
import anystream.models.api.Notification
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.SwitchProfileResponse
import anystream.models.toPublic
import anystream.util.ClientAddress
import anystream.util.ClientDevice
import anystream.util.ObjectId
import anystream.util.SqlSessionStorage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Duration

private const val PIN_VERSION_LENGTH = 16
private val PROFILE_PERMISSIONS = setOf(Permission.ViewCollection)

/** Of the hash, whose salt nobody else knows, so it says nothing about the PIN. */
private val User.pinVersion: String?
    get() = pinHash?.let { hash ->
        MessageDigest
            .getInstance("SHA-256")
            .digest(hash.encodeToByteArray())
            .toHexString()
            .take(PIN_VERSION_LENGTH)
    }

sealed class SwitchProfileResult {
    class Switched(
        val response: SwitchProfileResponse,
    ) : SwitchProfileResult()

    /** Also when the session has ended meanwhile. */
    data object NotFound : SwitchProfileResult()

    data object WrongPin : SwitchProfileResult()

    /** Somebody who can do more than watch needs a PIN before others can switch to them. */
    data object PinRequired : SwitchProfileResult()

    /** Without a PIN of their own, others could switch to the user, who can do more than watch. */
    data object OwnerPinRequired : SwitchProfileResult()

    class TooManyAttempts(
        val wait: Duration,
    ) : SwitchProfileResult()
}

sealed class AddProfileResult {
    class Added(
        val profile: Profile,
    ) : AddProfileResult()

    class Refused(
        val error: HouseholdError,
    ) : AddProfileResult()
}

/**
 * A household is a user who signs in, the profiles they manage, and accounts of others who agreed to be added. Everyone in
 * it can switch to the others on a device where that user signed in. Where an added account signs in, it is alone.
 */
@SingleIn(ServerScope::class)
@Inject
class HouseholdService(
    private val householdDao: HouseholdDao,
    private val requestDao: HouseholdRequestDao,
    private val userDao: UserDao,
    private val userAccessDao: UserAccessDao,
    private val sessionStorage: SqlSessionStorage,
    private val loginThrottle: LoginThrottle,
    private val userService: UserService,
    private val bus: NotificationBus,
) {
    /** Everyone who [session] can switch to, and who uses it now. */
    suspend fun fetchProfiles(session: UserSession): List<Profile> {
        val user = userDao.fetchUser(session.userId) ?: return emptyList()
        val ownerId = findOwnerId(session, user)
        return householdDao
            .fetchMembers(ownerId)
            .filter { it.disabled != true }
            .map {
                if (user.id == ownerId && it.householdId != null) {
                    managedProfile(it)
                } else {
                    val isOwn = it.id == user.id
                    Profile(
                        user = it.toPublic(),
                        hasPin = it.pinHash != null,
                        addedTo = it.joinedHouseholdId?.let { id -> userDao.fetchUser(id) }?.displayName,
                        pinVersion = it.pinVersion,
                        needsPin = if (isOwn && it.householdId == null) householdDao.needsPin(it.id) else null,
                    )
                }
            }
    }

    /** Whose household [user] can use in [session]. */
    private fun findOwnerId(
        session: UserSession,
        user: User,
    ): UserId = user.householdId ?: session.ownerId?.takeIf { it == user.joinedHouseholdId } ?: user.id

    private suspend fun managedProfile(user: User): Profile =
        Profile(
            user = user.toPublic(),
            hasPin = user.pinHash != null,
            access = userAccessDao.findAccess(user.id, PROFILE_PERMISSIONS),
            limits = userAccessDao.fetchLimits(user.id),
            pinVersion = user.pinVersion,
        )

    /** @return the user that [session] can change: themself and the profiles they manage, but nobody from a managed profile. */
    suspend fun findManaged(
        session: UserSession,
        userId: UserId,
    ): User? = userDao.fetchUser(userId)?.takeIf { userDao.fetchUser(session.userId)?.manages(it) == true }

    private fun User.manages(user: User): Boolean = householdId == null && (user.id == id || user.householdId == id)

    /** The user of [session] when others can be added to their household. */
    private suspend fun findOwner(session: UserSession): User? =
        userDao.fetchUser(session.userId)?.takeIf { it.householdId == null && it.joinedHouseholdId == null }

    /**
     * Whether [session] is of an added account whose password wasn't entered. The household only has access until the account
     * leaves it, so the session must not create any that lasts longer, like an API key, nor change how the account is protected.
     */
    suspend fun isBorrowed(session: UserSession): Boolean =
        session.ownerId != null && userDao.fetchUser(session.userId)?.householdId == null

    private val Set<Permission>.isMoreThanWatching: Boolean get() = (this - Permission.ViewCollection).isNotEmpty()

    private suspend fun hashPin(pin: String): String = withContext(Dispatchers.Default) { hashSecret(pin) }

    private fun refuse(reason: HouseholdError.Reason) = AddProfileResult.Refused(HouseholdError(reason))

    /** Also sets the PIN of the owner when they have none and need one. */
    suspend fun createProfile(
        session: UserSession,
        body: ProfileBody,
    ): AddProfileResult {
        val owner = findOwner(session) ?: return refuse(HouseholdError.Reason.NOT_ALLOWED)
        // The one from now, in case it is removed in this moment.
        val ownerPinHash = owner.pinHash ?: body.ownerPin?.let { hashPin(it) }
        if (ownerPinHash == null && householdDao.needsPin(owner.id)) return refuse(HouseholdError.Reason.OWNER_PIN_REQUIRED)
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
        val created = householdDao.insertProfile(profile, body.access ?: ContentAccess.All, ownerPinHash)
            ?: return refuse(HouseholdError.Reason.TOO_MANY_PROFILES)
        return AddProfileResult.Added(managedProfile(created))
    }

    /** The other person agrees by signing in, which needs the same as a login but doesn't create a session. */
    suspend fun addAccount(
        session: UserSession,
        body: AddAccountBody,
        clientAddress: ClientAddress,
    ): AddProfileResult {
        val owner = findOwner(session) ?: return refuse(HouseholdError.Reason.NOT_ALLOWED)
        val ownerPinHash = owner.pinHash ?: body.ownerPin?.let { hashPin(it) }
        if (ownerPinHash == null && householdDao.needsPin(owner.id)) return refuse(HouseholdError.Reason.OWNER_PIN_REQUIRED)
        val login = userService.checkLogin(
            body = CreateSessionBody(body.username.trim(), body.password, body.code),
            clientAddress = clientAddress,
            accepts = { it.pinHash != null || body.pin != null || !householdDao.needsPin(it.id) },
        )
        if (login is LoginResult.Refused) {
            return AddProfileResult.Refused(HouseholdError(HouseholdError.Reason.LOGIN_REFUSED, login.error))
        }
        val account = (login as? LoginResult.Success)?.login?.user ?: return refuse(HouseholdError.Reason.PIN_REQUIRED)
        val accountPinHash = account.pinHash ?: body.pin?.let { hashPin(it) }
        // Their requests end with it.
        val involved = requestDao.fetchInvolved(account.id)
        return when (householdDao.addAccount(owner.id, account, ownerPinHash, accountPinHash)) {
            AddAccountResult.ADDED -> {
                involved.forEach { bus.tryEmit(Notification.HouseholdRequestsChanged(it)) }
                AddProfileResult.Added(Profile(account.toPublic(), hasPin = accountPinHash != null, addedTo = owner.displayName))
            }

            AddAccountResult.NOT_FOUND -> {
                refuse(HouseholdError.Reason.NOT_ALLOWED)
            }

            AddAccountResult.TOO_MANY_PROFILES -> {
                refuse(HouseholdError.Reason.TOO_MANY_PROFILES)
            }

            AddAccountResult.IN_HOUSEHOLD -> {
                refuse(HouseholdError.Reason.IN_HOUSEHOLD)
            }

            AddAccountResult.HAS_PROFILES -> {
                refuse(HouseholdError.Reason.HAS_PROFILES)
            }
        }
    }

    /** By the owner of the household or the account itself, which stays as it is otherwise. */
    suspend fun removeAccount(
        session: UserSession,
        accountId: UserId,
    ): Boolean {
        val ownerId = userDao.fetchUser(accountId)?.joinedHouseholdId ?: return false
        if (session.userId != ownerId && session.userId != accountId) return false
        return householdDao.removeAccount(ownerId, accountId).also { if (it) sessionStorage.notifyEnded() }
    }

    suspend fun updateProfile(
        profile: User,
        body: ProfileBody,
    ) = householdDao.updateProfile(profile.id, body.name, body.avatarColor, body.access.takeIf { profile.householdId != null })

    /**
     * @param pin null removes it.
     * @return false when it can't be removed, see [HouseholdDao.removePin].
     */
    suspend fun updatePin(
        profile: User,
        pin: String?,
    ): Boolean {
        if (pin == null) return householdDao.removePin(profile.id)
        householdDao.updatePin(profile.id, hashPin(pin))
        return true
    }

    /** Deletes a managed profile with everything it has watched, and signs out the devices that use it. */
    suspend fun deleteProfile(profile: User): Boolean {
        check(profile.householdId != null)
        val isDeleted = userDao.deleteUser(profile.id) == DeleteUserResult.DELETED
        if (isDeleted) sessionStorage.notifyEnded()
        return isDeleted
    }

    /**
     * Replaces the session [sessionId] with one of [userId], who is in the same household. For its own user it only checks the
     * PIN, and the session stays.
     */
    suspend fun switchProfile(
        sessionId: SessionId,
        session: UserSession,
        userId: UserId,
        pin: String?,
        device: ClientDevice?,
    ): SwitchProfileResult {
        val current = userDao.fetchUser(session.userId) ?: return SwitchProfileResult.NotFound
        val ownerId = findOwnerId(session, current)
        val target = userDao
            .fetchUser(userId)
            ?.takeIf { it.id == ownerId || it.householdId == ownerId || it.joinedHouseholdId == ownerId }
            ?.takeIf { it.disabled != true }
            ?: return SwitchProfileResult.NotFound

        if (current.id == ownerId && target.id != ownerId && current.pinHash == null && householdDao.needsPin(ownerId)) {
            return SwitchProfileResult.OwnerPinRequired
        }

        val ownerPermissions = session.ownerPermissions?.takeIf { current.id != ownerId } ?: session.permissions
        val login = when {
            target.id == ownerId -> {
                UserLogin(target, ownerPermissions)
            }

            // Only their password gives more, as a PIN is much easier to guess.
            target.householdId == null -> {
                UserLogin(target, userDao.fetchPermissions(target.id).limitTo(PROFILE_PERMISSIONS), ownerPermissions, ownerId)
            }

            else -> {
                UserLogin(target, PROFILE_PERMISSIONS, ownerPermissions, ownerId)
            }
        }
        val pinHash = target.pinHash
        if (pinHash != null) {
            if (pin == null) return SwitchProfileResult.WrongPin
            loginThrottle.startPin(target.id)?.let { return SwitchProfileResult.TooManyAttempts(it) }
            if (!withContext(Dispatchers.Default) { isSecretOf(pin, pinHash) }) return SwitchProfileResult.WrongPin
            loginThrottle.succeedPin(target.id)
        } else if (target.id != current.id && (login.permissions.isMoreThanWatching || householdDao.needsPin(target.id))) {
            return SwitchProfileResult.PinRequired
        }

        if (target.id == current.id) {
            return SwitchProfileResult.Switched(SwitchProfileResponse(sessionId.value, target.toPublic(), session.permissions))
        }
        val token = sessionStorage.replace(sessionId, login, device) ?: return SwitchProfileResult.NotFound
        return SwitchProfileResult.Switched(SwitchProfileResponse(token.value, target.toPublic(), login.permissions))
    }
}
