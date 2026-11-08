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
import anystream.data.UserSession
import anystream.db.InviteCodeDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.api.*
import anystream.util.ObjectId
import anystream.util.SqlSessionStorage
import anystream.util.secureRandom
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.bouncycastle.crypto.generators.OpenBSDBCrypt
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock

private const val SALT_BYTES = 16
private const val BCRYPT_COST = 10
private const val INVITE_CODE_SIZE = 32

@SingleIn(ServerScope::class)
@Inject
class UserService(
    private val queries: UserDao,
    private val inviteCodeDao: InviteCodeDao,
    private val config: AnyStreamConfig,
    private val sessionStorage: SqlSessionStorage,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val pairingCodes = ConcurrentHashMap<String, PairingMessage>()

    suspend fun getUser(userId: UserId): User? {
        return queries.fetchUser(userId)
    }

    suspend fun getUserByName(username: String): User? {
        return queries.fetchUserByUsername(username)
    }

    suspend fun getUsers(): List<User> {
        return queries.fetchUsers().toMutableList()
    }

    suspend fun deleteUser(userId: UserId): Boolean {
        return queries.deleteUser(userId).also { sessionStorage.evictUser(userId) }
    }

    suspend fun createInviteCode(
        userId: UserId,
        permissions: Set<Permission>,
    ): InviteCode? {
        return inviteCodeDao.createInviteCode(
            secret = secureRandom.nextBytes(INVITE_CODE_SIZE).toHexString(),
            permissions = permissions,
            userId = userId,
        )
    }

    suspend fun getInvites(byUserId: UserId?): List<InviteCode> {
        return inviteCodeDao.fetchInviteCodes(byUserId)
    }

    suspend fun deleteInvite(
        inviteCode: String,
        byUserId: UserId?,
    ): Boolean {
        return inviteCodeDao.deleteInviteCode(inviteCode, byUserId)
    }

    suspend fun createUser(body: CreateUserBody): CreateUserResponse {
        val username = body.username.lowercase()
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

        val inviteCode = body.inviteCode?.let { inviteCodeDao.fetchInviteCode(it) }

        // Use permissions from provided invite code if it exists
        val permissions = inviteCode?.permissions
            // If no users exist, create user 1 with GLOBAL permission
            ?: setOf(Permission.Global).takeIf { queries.countUsers() == 0 }
            // otherwise ignore creation request
            ?: return CreateUserResponse.Error(
                reason = CreateUserResponse.ErrorReason.SignupDisabled,
            )

        val now = Clock.System.now()
        val newUser = queries.insertUser(
            User(
                id = UserId(ObjectId.next()),
                username = username,
                displayName = body.username,
                createdAt = now,
                updatedAt = now,
                passwordHash = hashPassword(body.password),
                authSource = AuthSource.INTERNAL,
            ),
            permissions = permissions,
        )
        if (inviteCode != null) {
            inviteCodeDao.deleteInviteCode(inviteCode.secret, null)
        }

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
        val permissions = when {
            provider.adminGroup in identity.groups -> {
                setOf(Permission.Global)
            }

            provider.viewerGroup in identity.groups -> {
                setOf(Permission.ViewCollection)
            }

            else -> {
                if (linkedUser?.authSource == AuthSource.OIDC) {
                    replaceOidcPermissions(linkedUser.id, emptySet())
                }
                return OidcLoginResult.Denied("You are not a member of a group that can access AnyStream.")
            }
        }

        if (linkedUser != null) return completeOidcLogin(linkedUser, permissions)

        if (username == null || username.length !in USERNAME_LENGTH_MIN..USERNAME_LENGTH_MAX) {
            return OidcLoginResult.Denied(
                "Your username must have $USERNAME_LENGTH_MIN to $USERNAME_LENGTH_MAX characters.",
            )
        }

        val existingUser = queries.fetchUserByUsername(username)
        if (existingUser != null) {
            val canLink = !queries.hasIdentity(existingUser.id) &&
                (existingUser.authSource != AuthSource.INTERNAL || provider.linkByUsername)
            if (!canLink) {
                logger.warn("Denied OIDC login: username belongs to user {}, which is not linked to it.", existingUser.id)
                return OidcLoginResult.Denied("An AnyStream account with your username already exists.")
            }
            logger.info("Linking user {} to their OIDC identity.", existingUser.id)
            queries.insertIdentity(existingUser.id, identity.issuer, identity.subject)
            val user = if (existingUser.authSource == AuthSource.INTERNAL) {
                existingUser.copy(authSource = AuthSource.BOTH).also { queries.updateUser(it) }
            } else {
                existingUser
            }
            return completeOidcLogin(user, permissions)
        }

        if (queries.countUsers() == 0 && Permission.Global !in permissions) {
            return OidcLoginResult.Denied("The first user must be a member of the '${provider.adminGroup}' group.")
        }

        val now = Clock.System.now()
        val newUser = queries.insertUser(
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
        )
        queries.insertIdentity(newUser.id, identity.issuer, identity.subject)
        return OidcLoginResult.Success(UserSession(newUser.id, permissions), isNewUser = true)
    }

    private suspend fun completeOidcLogin(
        user: User,
        permissions: Set<Permission>,
    ): OidcLoginResult {
        // Users with a password keep the permissions stored for it.
        if (user.authSource == AuthSource.OIDC) {
            replaceOidcPermissions(user.id, permissions)
        }
        return OidcLoginResult.Success(UserSession(user.id, permissions), isNewUser = false)
    }

    private suspend fun replaceOidcPermissions(
        userId: UserId,
        permissions: Set<Permission>,
    ) {
        if (queries.fetchPermissions(userId) == permissions) return
        queries.replacePermissions(userId, permissions)
        sessionStorage.evictUser(userId)
    }

    suspend fun updateUser(
        userId: UserId,
        body: UpdateUserBody,
    ): Boolean {
        val user = queries.fetchUser(userId) ?: return false

        // Attempt password verification and update first, if this fails
        // any other updates will be ignored.
        val newPassword = body.password
        val currentPassword = body.currentPassword
        val newPasswordHash =
            if (user.authSource != AuthSource.OIDC && !newPassword.isNullOrBlank() && !currentPassword.isNullOrBlank()) {
                if (verifyPassword(currentPassword, checkNotNull(user.passwordHash))) {
                    hashPassword(newPassword)
                } else {
                    return false
                }
            } else {
                null
            }

        val updatedUser = user.copy(
            displayName = body.displayName,
            passwordHash = newPasswordHash ?: user.passwordHash,
        )
        return queries.updateUser(updatedUser)
    }

    fun getPairingMessage(
        pairingCode: String,
        registerCode: Boolean,
    ): PairingMessage? {
        return if (registerCode) {
            pairingCodes.getOrPut(pairingCode) { PairingMessage.Idle }
        } else {
            pairingCodes[pairingCode]
        }
    }

    suspend fun verifyPairingSecret(
        pairingCode: String,
        secret: String,
    ): CreateSessionResponse? {
        val pairingMessage = pairingCodes.remove(pairingCode)
        val pairingSecret = (pairingMessage as? PairingMessage.Authorized)?.secret
        return if (pairingSecret == secret) {
            val user = queries.fetchUser(UserId(pairingMessage.userId)) ?: return null
            val permissions = queries.fetchPermissions(checkNotNull(user.id))
            CreateSessionResponse.Success(user.toPublic(), permissions)
        } else {
            null
        }
    }

    suspend fun createSession(
        body: CreateSessionBody,
        parent: UserSession?,
    ): CreateSessionResponse? {
        if (body.username.run { isBlank() || length !in USERNAME_LENGTH_MIN..USERNAME_LENGTH_MAX }) {
            return CreateSessionResponse.Error(
                CreateSessionResponse.UsernameError.INVALID,
            )
        }

        val username = body.username.lowercase()
        if (pairingCodes.containsKey(body.password)) {
            val session =
                parent ?: return CreateSessionResponse.Error(
                    CreateSessionResponse.UsernameError.INVALID,
                )

            val user = queries.fetchUserByUsername(username) ?: return null
            return if (session.userId == user.id) {
                pairingCodes[body.password] = PairingMessage.Authorized(
                    pairingCode = body.password,
                    secret = secureRandom.nextBytes(28).toHexString(),
                    userId = session.userId.value,
                )
                CreateSessionResponse.Success(user.toPublic(), session.permissions)
            } else {
                pairingCodes[body.password] = PairingMessage.Failed
                CreateSessionResponse.Error(
                    passwordError = CreateSessionResponse.PasswordError.INCORRECT,
                )
            }
        }

        if (body.password.run { isBlank() || length !in PASSWORD_LENGTH_MIN..PASSWORD_LENGTH_MAX }) {
            return CreateSessionResponse.Error(
                passwordError = CreateSessionResponse.PasswordError.INVALID,
            )
        }

        val user = queries.fetchUserByUsername(username)
            ?: return CreateSessionResponse.Error(
                usernameError = CreateSessionResponse.UsernameError.NOT_FOUND,
            )
        val permissions = queries.fetchPermissions(checkNotNull(user.id)).toSet()

        if (user.authSource == AuthSource.OIDC) {
            return CreateSessionResponse.Error(
                reason = CreateSessionResponse.ErrorReason.OidcRequired,
            )
        }

        return if (verifyPassword(body.password, checkNotNull(user.passwordHash))) {
            CreateSessionResponse.Success(user.toPublic(), permissions)
        } else {
            CreateSessionResponse.Error(
                passwordError = CreateSessionResponse.PasswordError.INCORRECT,
            )
        }
    }

    fun hashPassword(password: String): String {
        require(password.length in PASSWORD_LENGTH_MIN..PASSWORD_LENGTH_MAX) {
            "Expected password to be in $PASSWORD_LENGTH_MIN..$PASSWORD_LENGTH_MAX but was ${password.length}"
        }
        val salt = secureRandom.nextBytes(SALT_BYTES)
        return OpenBSDBCrypt.generate(password.encodeToByteArray(), salt, BCRYPT_COST)
    }

    fun verifyPassword(
        checkPassword: String,
        hashString: String,
    ): Boolean {
        return OpenBSDBCrypt.checkPassword(hashString, checkPassword.toCharArray())
    }
}
