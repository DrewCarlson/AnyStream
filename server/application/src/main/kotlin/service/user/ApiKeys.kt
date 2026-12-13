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

import anystream.data.UserSession
import anystream.db.ApiKeyDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.ApiKey
import anystream.models.Permission
import anystream.models.UserId
import anystream.util.ObjectId
import anystream.util.secureRandom
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Tells keys from other tokens, and is recognized by tools that look for leaked secrets. */
const val API_KEY_PREFIX = "ask_"
private const val KEY_BYTES = 32
private val LAST_USED_INTERVAL = 5.minutes

/** What a valid key allows, as if its user had signed in. */
class ApiKeyLogin(
    val session: UserSession,
    val isReadOnly: Boolean,
)

/** Personal keys, with which programs use the API for a user. */
@SingleIn(ServerScope::class)
@Inject
class ApiKeys(
    private val apiKeyDao: ApiKeyDao,
    private val userDao: UserDao,
    private val scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun findAll(userId: UserId): List<ApiKey> = apiKeyDao.findAll(userId)

    /** Returns the key too, which is only known now. */
    suspend fun create(
        session: UserSession,
        name: String,
        isReadOnly: Boolean,
        expiresAt: Instant?,
    ): Pair<String, ApiKey> {
        val key = API_KEY_PREFIX + secureRandom.nextBytes(KEY_BYTES).toHexString()
        val stored = ApiKey(
            id = ObjectId.next(),
            userId = session.userId,
            name = name,
            keyHash = hash(key),
            permissions = session.permissions,
            isReadOnly = isReadOnly,
            createdAt = Clock.System.now(),
            expiresAt = expiresAt,
        )
        apiKeyDao.insert(stored)
        return key to stored
    }

    suspend fun delete(
        userId: UserId,
        id: String,
    ): Boolean = apiKeyDao.delete(userId, id)

    /** Null when the key isn't valid. The user is read for each request, so a change of them applies at once. */
    suspend fun authenticate(key: String): ApiKeyLogin? {
        val stored = apiKeyDao.find(hash(key)) ?: return null
        val now = Clock.System.now()
        if (stored.expiresAt.let { it != null && it <= now }) return null
        // Profiles keep their own permissions, but can't be used once the user who manages them can't watch anymore.
        val ownerId = userDao.fetchUser(stored.userId)?.householdId
        if (ownerId != null && !Permission.check(Permission.ViewCollection, userDao.fetchCurrentPermissions(ownerId))) return null
        markUsed(stored, now)
        val permissions = userDao.fetchPermissions(stored.userId).limitTo(stored.permissions)
        return ApiKeyLogin(UserSession(stored.userId, permissions), stored.isReadOnly)
    }

    /** Without delaying the request. */
    private fun markUsed(
        key: ApiKey,
        now: Instant,
    ) {
        if (key.lastUsedAt.let { it != null && now - it < LAST_USED_INTERVAL }) return
        scope.launch {
            try {
                apiKeyDao.updateLastUsed(key.id, now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to store when an API key was used", e)
            }
        }
    }

    private fun hash(key: String): String = MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).toHexString()
}

/** What both allow, as [Permission.Global] includes all others. */
internal fun Set<Permission>.limitTo(other: Set<Permission>): Set<Permission> =
    when {
        Permission.Global in this -> other
        Permission.Global in other -> this
        else -> this intersect other
    }
