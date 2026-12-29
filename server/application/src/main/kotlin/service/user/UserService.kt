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
package anystream.service.user

import anystream.config.AnyStreamConfig
import anystream.data.UserLogin
import anystream.db.ChangeUserResult
import anystream.db.DeleteUserResult
import anystream.db.InviteCodeDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.UserLimitsDao
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.api.*
import anystream.util.ClientAddress
import anystream.util.ObjectId
import anystream.util.SqlSessionStorage
import anystream.util.secureRandom
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.generators.OpenBSDBCrypt
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val SALT_BYTES = 16
private const val BCRYPT_COST = 10
private const val INVITE_CODE_SIZE = 32
private val INVITE_DURATION = 7.days

private val INVITE_OPTIONS = InviteOptions(
    viewers = InviteLimits(
        maxUses = 1000,
        allowsAnyUses = true,
        minSeconds = 1.hours.inWholeSeconds,
        maxSeconds = 3650.days.inWholeSeconds,
        allowsNever = true,
    ),
    others = InviteLimits(
        maxUses = 1,
        allowsAnyUses = false,
        minSeconds = 1.hours.inWholeSeconds,
        maxSeconds = 30.days.inWholeSeconds,
        allowsNever = false,
    ),
    defaultSeconds = INVITE_DURATION.inWholeSeconds,
)

/** Checked when there is no password to compare, so the time doesn't tell that a user doesn't exist. */
private const val NO_PASSWORD_HASH = "$2y$10\$uHBdQFb5YgpLrrJzFmPXteBgDxQn6zEoCzcYO1qfVOjYOvCUr.9Qq"

sealed class LoginResult {
    class Success(
        val login: UserLogin,
    ) : LoginResult()

    /** The user approved another device. */
    class Paired(
        val login: UserLogin,
    ) : LoginResult()

    class Refused(
        val error: CreateSessionResponse.Error,
    ) : LoginResult()
}

sealed class UpdateUserResult {
    data object Updated : UpdateUserResult()

    data object NotFound : UpdateUserResult()

    data class Refused(
        val error: UpdateUserError,
    ) : UpdateUserResult()

    data class TooManyAttempts(
        val wait: Duration,
    ) : UpdateUserResult()
}

sealed class SignupResult {
    class Answered(
        val response: CreateUserResponse,
    ) : SignupResult()

    class TooManyAttempts(
        val wait: Duration,
    ) : SignupResult()
}

sealed class ManageUserResult {
    data object Changed : ManageUserResult()

    data object NotFound : ManageUserResult()

    data class Refused(
        val reason: ChangeUserError.Reason,
    ) : ManageUserResult()

    data class InvalidPassword(
        val error: UpdateUserError,
    ) : ManageUserResult()
}

@SingleIn(ServerScope::class)
@Inject
class UserService(
    private val queries: UserDao,
    private val inviteCodeDao: InviteCodeDao,
    private val config: AnyStreamConfig,
    private val sessionStorage: SqlSessionStorage,
    private val loginThrottle: LoginThrottle,
    private val userAccessDao: UserAccessDao,
    private val userLimitsDao: UserLimitsDao,
    private val twoStepLogin: TwoStepLogin,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val isOidcEnabled = config.oidc.enable && config.oidc.provider != null
    val pairingCodes = PairingCodes()

    suspend fun getUser(userId: UserId): User? {
        return queries.fetchUser(userId)
    }

    suspend fun getUsers(): List<User> {
        return queries.fetchUsers().toMutableList()
    }

    suspend fun deleteUser(userId: UserId): DeleteUserResult {
        return queries.deleteUser(userId, isOidcEnabled).also { result ->
            if (result == DeleteUserResult.DELETED) sessionStorage.notifyEnded()
        }
    }

    suspend fun getManagedUsers(): List<ManagedUser> {
        val permissions = queries.fetchPermissions()
        val access = userAccessDao.fetchLimits()
        val limits = userLimitsDao.fetchAll()
        val twoStepUsers = twoStepLogin.fetchUserIds()
        val users = queries.fetchUsers()
        val usernames = users.associate { it.id to it.username }
        // Profiles come after the user who manages them.
        val order = compareBy<User>({ usernames[it.householdId ?: it.id] }, { it.householdId != null }, { it.displayName })
        return users.sortedWith(order).map { user ->
            ManagedUser(
                user = user.toPublic(),
                permissions = permissions[user.id].orEmpty(),
                // Older clients can't read the other one.
                authSource = if (user.authSource == AuthSource.MANAGED) AuthSource.INTERNAL else user.authSource,
                isDisabled = user.disabled == true,
                createdAt = user.createdAt,
                lastLoginAt = user.lastLoginAt,
                arePermissionsManaged = user.permissionsManaged == true,
                access = access[user.id] ?: ContentAccess.All,
                managedBy = user.householdId,
                limits = limits[user.id] ?: UserStreamLimits(),
                hasTwoStepLogin = user.id in twoStepUsers,
            )
        }
    }

    /** Signs the user out everywhere. */
    suspend fun changePermissions(
        userId: UserId,
        permissions: Set<Permission>,
        adminId: UserId,
    ): ManageUserResult =
        manageUser(userId, adminId) { user ->
            when (user.authSource) {
                // The groups of the provider would replace them at the next login.
                AuthSource.OIDC -> ManageUserResult.Refused(ChangeUserError.Reason.MANAGED_BY_PROVIDER)

                AuthSource.MANAGED -> ManageUserResult.Refused(ChangeUserError.Reason.MANAGED_PROFILE)

                else -> queries.managePermissions(userId, permissions, isOidcEnabled).toResult()
            }
        }

    /** A disabled user is signed out everywhere and can't log in. */
    suspend fun changeDisabled(
        userId: UserId,
        isDisabled: Boolean,
        adminId: UserId,
    ): ManageUserResult = manageUser(userId, adminId) { queries.updateDisabled(userId, isDisabled, isOidcEnabled).toResult() }

    /** Signs the user out everywhere. */
    suspend fun resetPassword(
        userId: UserId,
        password: String,
        adminId: UserId,
    ): ManageUserResult =
        manageUser(userId, adminId) { user ->
            val error = newPasswordError(password)
            when {
                user.authSource == AuthSource.OIDC -> {
                    ManageUserResult.Refused(ChangeUserError.Reason.MANAGED_BY_PROVIDER)
                }

                user.authSource == AuthSource.MANAGED -> {
                    ManageUserResult.Refused(ChangeUserError.Reason.MANAGED_PROFILE)
                }

                error != null -> {
                    ManageUserResult.InvalidPassword(UpdateUserError(error))
                }

                queries.replacePassword(userId, withContext(Dispatchers.Default) { hashPassword(password) }) -> {
                    ManageUserResult.Changed
                }

                else -> {
                    ManageUserResult.NotFound
                }
            }
        }

    /** For a user who can't create codes any more. Signs them out everywhere. */
    suspend fun removeTwoStepLogin(
        userId: UserId,
        adminId: UserId,
    ): ManageUserResult =
        manageUser(userId, adminId) {
            twoStepLogin.reset(userId)
            ManageUserResult.Changed
        }

    /** Administrators can't lock themselves out, and change their own password by entering the current one. */
    private suspend fun manageUser(
        userId: UserId,
        adminId: UserId,
        change: suspend (User) -> ManageUserResult,
    ): ManageUserResult {
        if (userId == adminId) return ManageUserResult.Refused(ChangeUserError.Reason.OWN_ACCOUNT)
        val user = queries.fetchUser(userId) ?: return ManageUserResult.NotFound
        return change(user).also { if (it == ManageUserResult.Changed) sessionStorage.notifyEnded() }
    }

    private fun ChangeUserResult.toResult(): ManageUserResult =
        when (this) {
            ChangeUserResult.CHANGED -> ManageUserResult.Changed
            ChangeUserResult.NOT_FOUND -> ManageUserResult.NotFound
            ChangeUserResult.LAST_ADMIN -> ManageUserResult.Refused(ChangeUserError.Reason.LAST_ADMIN)
        }

    val inviteOptions: InviteOptions get() = INVITE_OPTIONS

    /** What is wrong with a new invite, null when it can be created. */
    fun findInviteProblem(body: CreateInviteBody): String? {
        val limits = inviteOptions.limitsFor(body.permissions)
        val maxUses = body.maxUses
        val expiry = body.expiry
        return when {
            body.name
                .orEmpty()
                .trim()
                .length > INVITE_NAME_LENGTH_MAX -> {
                "The name can have up to $INVITE_NAME_LENGTH_MAX characters."
            }

            if (maxUses == null) !limits.allowsAnyUses else maxUses !in 1..limits.maxUses -> {
                if (limits.maxUses == 1) {
                    "Invites that allow more than watching are for one account."
                } else {
                    "Choose 1 to ${limits.maxUses} accounts."
                }
            }

            expiry is InviteExpiry.Never && !limits.allowsNever -> {
                "Invites that allow more than watching have to expire."
            }

            expiry is InviteExpiry.After && expiry.seconds !in limits.minSeconds..limits.maxSeconds -> {
                "Choose a time from 1 hour to ${limits.maxSeconds.seconds.inWholeDays} days."
            }

            else -> {
                null
            }
        }
    }

    /** Check it with [findInviteProblem] first. */
    suspend fun createInvite(
        userId: UserId,
        body: CreateInviteBody,
    ): Invite? {
        val now = Clock.System.now()
        val invite = createInviteCode(
            userId = userId,
            permissions = body.permissions,
            access = body.access,
            name = body.name?.trim()?.ifEmpty { null },
            maxUses = body.maxUses,
            expiresAt = when (val expiry = body.expiry) {
                null -> now + INVITE_DURATION
                InviteExpiry.Never -> null
                is InviteExpiry.After -> now + expiry.seconds.seconds
            },
        ) ?: return null
        logger.info(
            "User {} created an invite. Accounts: {}, expires: {}",
            userId,
            invite.maxUses ?: "no limit",
            invite.expiresAt ?: "never",
        )
        return invite.toInvite()
    }

    suspend fun createInviteCode(
        userId: UserId,
        permissions: Set<Permission>,
        access: ContentAccess,
        name: String? = null,
        maxUses: Int? = 1,
        expiresAt: Instant? = Clock.System.now() + INVITE_DURATION,
    ): InviteCode? {
        return inviteCodeDao.createInviteCode(
            secret = secureRandom.nextBytes(INVITE_CODE_SIZE).toHexString(),
            permissions = permissions,
            access = access,
            userId = userId,
            expiresAt = expiresAt,
            name = name,
            maxUses = maxUses,
        )
    }

    /** Null when the invite was used up, ended, deleted or has expired. */
    private suspend fun findInvite(secret: String): InviteCode? =
        inviteCodeDao.fetchInviteCode(secret)?.takeUnless { it.toInvite().isPast(Clock.System.now()) }

    private fun InviteCode.toInvite(users: List<InvitedUser> = emptyList()) =
        Invite(
            secret = secret,
            permissions = permissions,
            createdByUserId = createdByUserId,
            expiresAt = expiresAt,
            access = access,
            name = name,
            maxUses = maxUses,
            useCount = useCount ?: 0,
            createdAt = createdAt,
            endedAt = endedAt,
            users = users,
        )

    /** @param includesPast also those that were used up or ended. */
    suspend fun getInvites(
        byUserId: UserId?,
        includesPast: Boolean = false,
    ): List<Invite> {
        val uses = inviteCodeDao.fetchUses()
        return inviteCodeDao.fetchInviteCodes(byUserId, includesPast).map { invite ->
            invite.toInvite(uses[invite.secret].orEmpty().map { (user, joinedAt) -> InvitedUser(user.toPublic(), joinedAt) })
        }
    }

    /** The accounts that were created with it stay. */
    suspend fun endInvite(
        inviteCode: String,
        byUserId: UserId?,
    ): Boolean = inviteCodeDao.endInviteCode(inviteCode, byUserId).also { if (it) logger.info("An invite was ended") }

    /** Like [endInvite], but also forgets who used it. */
    suspend fun deleteInvite(
        inviteCode: String,
        byUserId: UserId?,
    ): Boolean {
        return inviteCodeDao.deleteInviteCode(inviteCode, byUserId)
    }

    /** Like [createUser], but slows down those who try with an invite which usernames are taken. */
    suspend fun signup(
        body: CreateUserBody,
        client: ClientAddress,
    ): SignupResult {
        val invite = body.inviteCode?.let { findInvite(it) }?.secret ?: return SignupResult.Answered(createUser(body))
        loginThrottle.startSignup(invite, client)?.let { return SignupResult.TooManyAttempts(it) }
        val response = createUser(body)
        if (response is CreateUserResponse.Success) loginThrottle.succeedSignup(invite, client)
        return SignupResult.Answered(response)
    }

    suspend fun createUser(body: CreateUserBody): CreateUserResponse {
        val username = body.username.lowercase()
        val inviteCode = body.inviteCode?.let { findInvite(it) }

        // Use permissions from provided invite code if it exists
        val permissions = inviteCode?.permissions
            // If no users exist, create user 1 with GLOBAL permission
            ?: setOf(Permission.Global).takeIf { queries.countUsers() == 0 }
            // Others don't learn which usernames are taken.
            ?: return CreateUserResponse.Error(
                reason = CreateUserResponse.ErrorReason.SignupDisabled,
            )

        val usernameError = when {
            body.username.isBlank() -> CreateUserResponse.UsernameError.BLANK
            body.username.length < USERNAME_LENGTH_MIN -> CreateUserResponse.UsernameError.TOO_SHORT
            body.username.length > USERNAME_LENGTH_MAX -> CreateUserResponse.UsernameError.TOO_LONG
            queries.fetchUserByUsername(username) != null -> CreateUserResponse.UsernameError.ALREADY_EXISTS
            else -> null
        }
        val passwordError = when {
            body.password.isBlank() -> CreateUserResponse.PasswordError.BLANK
            body.password.length < PASSWORD_LENGTH_MIN -> CreateUserResponse.PasswordError.TOO_SHORT
            body.password.length > PASSWORD_LENGTH_MAX -> CreateUserResponse.PasswordError.TOO_LONG
            else -> null
        }

        if (usernameError != null || passwordError != null) {
            return CreateUserResponse.Error(usernameError, passwordError)
        }

        val now = Clock.System.now()
        val user = User(
            id = UserId(ObjectId.next()),
            username = username,
            displayName = body.username,
            createdAt = now,
            updatedAt = now,
            passwordHash = withContext(Dispatchers.Default) { hashPassword(body.password) },
            authSource = AuthSource.INTERNAL,
        )
        // Another signup can use the invite or be the first one at the same time.
        val newUser = if (inviteCode == null) {
            queries.insertFirstUser(user, permissions)
        } else {
            queries.insertInvitedUser(user, inviteCode)
        }
        if (newUser == null) {
            val isTaken = inviteCode != null && findInvite(inviteCode.secret) != null && queries.fetchUserByUsername(username) != null
            return if (isTaken) {
                CreateUserResponse.Error(usernameError = CreateUserResponse.UsernameError.ALREADY_EXISTS)
            } else {
                CreateUserResponse.Error(reason = CreateUserResponse.ErrorReason.SignupDisabled)
            }
        }
        if (inviteCode != null) logger.info("User {} joined with an invite of user {}", newUser.id, inviteCode.createdByUserId)

        return CreateUserResponse.Success(newUser.toPublic(), permissions)
    }

    /**
     * Usernames are only used to link accounts that already used OIDC before
     * identities were stored, or when `link_by_username` is enabled.
     */
    suspend fun loginWithOidc(identity: OidcIdentity): OidcLoginResult {
        val provider = checkNotNull(config.oidc.provider)
        val username = identity.username?.lowercase()
        val linkedUser = queries.fetchUserByIdentity(identity.issuer, identity.subject)
        if (linkedUser?.disabled == true) return OidcLoginResult.Denied(OidcLoginError.ACCOUNT_DISABLED)
        val permissions = when {
            provider.adminGroup in identity.groups -> {
                setOf(Permission.Global)
            }

            provider.viewerGroup in identity.groups -> {
                setOf(Permission.ViewCollection)
            }

            else -> {
                val user = linkedUser ?: username
                    ?.let { queries.fetchUserByUsername(it) }
                    ?.takeIf { it.authSource in setOf(AuthSource.OIDC, AuthSource.BOTH) && !queries.hasIdentity(it.id) }
                if (user != null) applyOidcPermissions(user, emptySet())
                logger.info(
                    "Denied OIDC login: `{}` has neither '{}' nor '{}'.",
                    provider.groupsField,
                    provider.adminGroup,
                    provider.viewerGroup,
                )
                return OidcLoginResult.Denied(OidcLoginError.NOT_ALLOWED)
            }
        }

        if (linkedUser != null) return completeOidcLogin(linkedUser, permissions)

        if (username == null || username.length !in USERNAME_LENGTH_MIN..USERNAME_LENGTH_MAX) {
            return OidcLoginResult.Denied(OidcLoginError.USERNAME_INVALID)
        }

        val existingUser = queries.fetchUserByUsername(username)
        if (existingUser != null) {
            val canLink = !queries.hasIdentity(existingUser.id) &&
                (existingUser.authSource != AuthSource.INTERNAL || provider.linkByUsername)
            if (!canLink) {
                // Another login of the same person has just created it.
                if (queries.fetchUserByIdentity(identity.issuer, identity.subject) != null) return loginWithOidc(identity)
                logger.warn("Denied OIDC login: username belongs to user {}, which is not linked to it.", existingUser.id)
                return OidcLoginResult.Denied(OidcLoginError.USERNAME_TAKEN)
            }
            if (existingUser.disabled == true) return OidcLoginResult.Denied(OidcLoginError.ACCOUNT_DISABLED)
            logger.info("Linking user {} to their OIDC identity.", existingUser.id)
            queries.insertIdentity(existingUser.id, identity.issuer, identity.subject)
            val user = if (existingUser.authSource == AuthSource.INTERNAL) {
                existingUser.copy(authSource = AuthSource.BOTH).also { queries.updateAuthSource(it.id, it.authSource) }
            } else {
                existingUser
            }
            return completeOidcLogin(user, permissions)
        }

        if (queries.countUsers() == 0 && Permission.Global !in permissions) {
            logger.info("Denied OIDC login: the first user must be a member of the group '{}'.", provider.adminGroup)
            return OidcLoginResult.Denied(OidcLoginError.ADMINISTRATOR_REQUIRED)
        }

        val now = Clock.System.now()
        val newUser = queries.insertUserWithIdentity(
            User(
                id = UserId(ObjectId.next()),
                username = username,
                displayName = username,
                createdAt = now,
                updatedAt = now,
                passwordHash = null,
                authSource = AuthSource.OIDC,
            ),
            permissions = permissions,
            issuer = identity.issuer,
            subject = identity.subject,
        ) ?: return loginWithOidc(identity)
        return OidcLoginResult.Success(UserLogin(newUser, permissions), isNewUser = true)
    }

    private suspend fun completeOidcLogin(
        user: User,
        permissions: Set<Permission>,
    ): OidcLoginResult {
        applyOidcPermissions(user, permissions)
        // New permissions refuse all logins from before, also this one.
        val current = queries.fetchUser(user.id) ?: return OidcLoginResult.Denied(OidcLoginError.ACCOUNT_DISABLED)
        val currentPermissions = if (current.permissionsManaged == true) queries.fetchPermissions(user.id) else permissions
        return OidcLoginResult.Success(UserLogin(current, currentPermissions), isNewUser = false)
    }

    /** Ends what the user could do before when the groups no longer allow it. */
    private suspend fun applyOidcPermissions(
        user: User,
        permissions: Set<Permission>,
    ) {
        val stored = queries.fetchPermissions(user.id)
        if (user.authSource == AuthSource.OIDC) {
            if (stored == permissions) return
            queries.replacePermissions(user.id, permissions)
        } else {
            // Users with a password keep the permissions stored for it.
            if (user.permissionsManaged == true || Permission.Global in stored) return
            if (!queries.updateProviderAdmin(user.id, isAdmin = Permission.Global in permissions)) return
        }
        sessionStorage.notifyEnded()
    }

    /** A new password ends all sessions of the user except [currentSession]. */
    suspend fun updateUser(
        userId: UserId,
        body: UpdateUserBody,
        currentSession: SessionId?,
    ): UpdateUserResult {
        val user = queries.fetchUser(userId) ?: return UpdateUserResult.NotFound

        val displayName = body.displayName
            .trim()
            .take(USERNAME_LENGTH_MAX)
            .ifEmpty { user.displayName }
        val newPassword = body.password
        if (newPassword == null) {
            val isUpdated = queries.updateDisplayName(userId, displayName)
            return if (isUpdated) UpdateUserResult.Updated else UpdateUserResult.NotFound
        }

        // A refused password also ignores the display name.
        fun refuse(error: UpdateUserError.PasswordError) = UpdateUserResult.Refused(UpdateUserError(error))
        val currentHash = user.passwordHash
        val currentPassword = body.currentPassword
        val newError = newPasswordError(newPassword)
        if (user.authSource == AuthSource.OIDC || currentHash == null) return refuse(UpdateUserError.PasswordError.NO_PASSWORD)
        if (newError != null) return refuse(newError)
        // Someone who found an open session must not be able to guess the password.
        loginThrottle.startPasswordChange(userId)?.let { return UpdateUserResult.TooManyAttempts(it) }
        if (currentPassword == null || !withContext(Dispatchers.Default) { verifyPassword(currentPassword, currentHash) }) {
            return refuse(UpdateUserError.PasswordError.INCORRECT)
        }
        loginThrottle.succeedPasswordChange(userId)
        val newHash = withContext(Dispatchers.Default) { hashPassword(newPassword) }
        return if (queries.updatePassword(userId, displayName, currentHash, newHash, currentSession)) {
            sessionStorage.notifyEnded()
            UpdateUserResult.Updated
        } else {
            // Another request changed the password first.
            refuse(UpdateUserError.PasswordError.INCORRECT)
        }
    }

    private fun newPasswordError(password: String): UpdateUserError.PasswordError? =
        when {
            password.isBlank() || password.length < PASSWORD_LENGTH_MIN -> UpdateUserError.PasswordError.TOO_SHORT
            password.length > PASSWORD_LENGTH_MAX -> UpdateUserError.PasswordError.TOO_LONG
            else -> null
        }

    /** The login of the user who approved the pairing, null when it isn't valid any more. */
    suspend fun redeemPairing(
        pairingCode: String,
        secret: String,
    ): UserLogin? = pairingCodes.redeem(pairingCode, secret)?.takeIf { sessionStorage.find(it.sessionId) != null }?.login

    /**
     * Unknown users, users without a password and wrong passwords get the same answer.
     *
     * @param sessionId of the device that sends it, needed to approve another device.
     */
    suspend fun login(
        body: CreateSessionBody,
        sessionId: SessionId?,
        clientAddress: ClientAddress,
    ): LoginResult {
        val username = body.username.lowercase()
        // Managed profiles have a longer username, as they never log in with it.
        // Older apps send all of a link that they have scanned.
        val pairingCode = PairingLink.findCode(body.password)
        if (pairingCode != null && pairingCodes[pairingCode] != null) return approvePairing(pairingCode, username, sessionId)
        return checkNotNull(checkLogin(body, clientAddress))
    }

    /**
     * Like [login] for a username and password.
     *
     * @param accepts asked when the password is right, before the code is used up.
     * @return null when it wasn't accepted.
     */
    suspend fun checkLogin(
        body: CreateSessionBody,
        clientAddress: ClientAddress,
        accepts: suspend (User) -> Boolean = { true },
    ): LoginResult? {
        val username = body.username.lowercase()
        if (body.username.run { isBlank() || length !in USERNAME_LENGTH_MIN..USERNAME_LENGTH_MAX }) {
            return refuseLogin(CreateSessionResponse.Error(CreateSessionResponse.UsernameError.INVALID))
        }

        if (body.password.run { isBlank() || length !in PASSWORD_LENGTH_MIN..PASSWORD_LENGTH_MAX }) {
            return refuseLogin(CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INVALID))
        }

        loginThrottle.start(username, clientAddress)?.let { wait ->
            return refuseLogin(
                CreateSessionResponse.Error(
                    passwordError = CreateSessionResponse.PasswordError.INCORRECT,
                    retryAfterSeconds = wait.inWholeSeconds.toInt() + 1,
                ),
            )
        }
        val user = queries.fetchUserByUsername(username)
        val passwordHash = user?.passwordHash?.takeIf { user.authSource != AuthSource.OIDC }
        val isCorrect = withContext(Dispatchers.Default) { verifyPassword(body.password, passwordHash ?: NO_PASSWORD_HASH) }
        if (user == null || passwordHash == null || !isCorrect) {
            return refuseLogin(CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT))
        }
        if (user.disabled != true) {
            if (!accepts(user)) return null
            // The attempt counts until the code is right, otherwise the password would give back the ones for guessing it.
            twoStepLogin.checkLogin(user.id, body.code)?.let { return refuseLogin(it) }
        }
        loginThrottle.succeed(username, clientAddress)
        if (user.disabled == true) {
            return refuseLogin(
                CreateSessionResponse.Error(
                    // Older apps don't know the reason.
                    passwordError = CreateSessionResponse.PasswordError.INCORRECT,
                    isDisabled = true,
                ),
            )
        }
        return LoginResult.Success(UserLogin(user, queries.fetchPermissions(user.id)))
    }

    private fun refuseLogin(error: CreateSessionResponse.Error) = LoginResult.Refused(error)

    private suspend fun approvePairing(
        code: String,
        username: String,
        sessionId: SessionId?,
    ): LoginResult {
        val session = sessionId?.let { sessionStorage.find(it) }
            ?: return refuseLogin(CreateSessionResponse.Error(CreateSessionResponse.UsernameError.INVALID))
        val user = queries.fetchUser(session.userId)
        if (user == null || user.username != username) {
            pairingCodes.decline(code)
            return refuseLogin(CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT))
        }
        val login = UserLogin(user, session.permissions, session.ownerPermissions, session.ownerId)
        if (!pairingCodes.authorize(code, PairingApproval(login, sessionId))) {
            return refuseLogin(CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT))
        }
        return LoginResult.Paired(login)
    }

    fun hashPassword(password: String): String {
        require(password.length in PASSWORD_LENGTH_MIN..PASSWORD_LENGTH_MAX) {
            "Expected password to be in $PASSWORD_LENGTH_MIN..$PASSWORD_LENGTH_MAX but was ${password.length}"
        }
        return hashSecret(password)
    }

    fun verifyPassword(
        checkPassword: String,
        hashString: String,
    ): Boolean {
        return isSecretOf(checkPassword, hashString)
    }
}

internal fun hashSecret(secret: String): String =
    OpenBSDBCrypt.generate(secret.encodeToByteArray(), secureRandom.nextBytes(SALT_BYTES), BCRYPT_COST)

internal fun isSecretOf(
    secret: String,
    hash: String,
): Boolean = OpenBSDBCrypt.checkPassword(hash, secret.toCharArray())
