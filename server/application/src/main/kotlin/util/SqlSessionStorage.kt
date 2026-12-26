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
package anystream.util

import anystream.data.UserLogin
import anystream.data.UserSession
import anystream.db.SessionsDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.Session
import anystream.models.SessionId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.server.sessions.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val SESSION_ID_BYTES = 28
private const val PUBLIC_ID_BYTES = 12
private val LAST_SEEN_INTERVAL = 5.minutes

private class SeenUpdate(
    val next: TimeMark,
    val hasDevice: Boolean,
)

/** What [userId] signed in with, null for what it didn't tell. */
data class SignIn(
    val userId: UserId,
    val deviceName: String?,
    val client: String?,
)

/** Sessions are created by [create] and never change, so the writes of Ktor are ignored. */
@SingleIn(ServerScope::class)
@Inject
class SqlSessionStorage(
    private val sessionsDao: SessionsDao,
    private val scope: CoroutineScope,
) : SessionStorage {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Counts how often sessions ended. */
    private val endings = MutableStateFlow(0)

    private val updates = ConcurrentHashMap<SessionId, SeenUpdate>()

    // Nobody has to wait when it isn't read.
    private val _newDevices = MutableSharedFlow<SignIn>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Logins of users with a device that had no other session of them. */
    val newDevices: SharedFlow<SignIn> = _newDevices.asSharedFlow()

    object Serializer : SessionSerializer<UserSession> {
        override fun serialize(session: UserSession): String {
            return json.encodeToString(session)
        }

        override fun deserialize(text: String): UserSession {
            return json.decodeFromString(text)
        }
    }

    /** Returns null when the account of [login] changed in a way that ends all sessions since they logged in. */
    suspend fun create(
        login: UserLogin,
        device: ClientDevice?,
    ): SessionId? {
        val session = createSession(login, device)
        // Read before, as the session that the device had is deleted after the login.
        val isKnown =
            sessionsDao.fetchSessions(session.userId).any { it.deviceName == session.deviceName && it.client == session.client }
        if (!sessionsDao.insert(session, login.user.loginVersion ?: 0)) return null
        if (!isKnown) _newDevices.tryEmit(SignIn(session.userId, session.deviceName, session.client))
        return session.id
    }

    /** Like [create], and ends the session [previous] in the same moment. Also returns null when that has ended before. */
    suspend fun replace(
        previous: SessionId,
        login: UserLogin,
        device: ClientDevice?,
    ): SessionId? {
        val session = createSession(login, device)
        if (!sessionsDao.replace(previous, session, login.user.loginVersion ?: 0)) return null
        notifyEnded()
        return session.id
    }

    private fun createSession(
        login: UserLogin,
        device: ClientDevice?,
    ): Session {
        val userId = login.user.id
        return Session(
            id = SessionId(secureRandom.nextBytes(SESSION_ID_BYTES).toHexString()),
            data = Serializer.serialize(
                UserSession(userId, login.permissions, ownerPermissions = login.ownerPermissions, ownerId = login.ownerId),
            ),
            userId = userId,
            publicId = secureRandom.nextBytes(PUBLIC_ID_BYTES).toHexString(),
            deviceName = device?.name,
            client = device?.client,
            createdAt = Clock.System.now(),
            lastSeenAt = Clock.System.now(),
        )
    }

    override suspend fun write(
        id: String,
        value: String,
    ) = Unit

    override suspend fun read(id: String): String = sessionsDao.find(SessionId(id)) ?: throw NoSuchElementException()

    override suspend fun invalidate(id: String) {
        sessionsDao.delete(SessionId(id))
        notifyEnded()
    }

    suspend fun find(id: SessionId): UserSession? = sessionsDao.find(id)?.run(Serializer::deserialize)

    /** Remember that the session is in use, at most every few minutes and without delaying its request. */
    fun markSeen(
        id: SessionId,
        device: ClientDevice?,
    ) {
        var isDue = false
        updates.values.removeIf { it.next.hasPassedNow() }
        updates.compute(id) { _, last ->
            // Sockets don't know the device.
            isDue = last == null || (device != null && !last.hasDevice)
            if (isDue) SeenUpdate(TimeSource.Monotonic.markNow() + LAST_SEEN_INTERVAL, device != null) else last
        }
        if (!isDue) return
        scope.launch {
            try {
                sessionsDao.updateLastSeen(id, Clock.System.now(), device?.name, device?.client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to store when a session was used", e)
            }
        }
    }

    suspend fun fetchSessions(userId: UserId): List<Session> = sessionsDao.fetchSessions(userId)

    suspend fun endSession(
        userId: UserId,
        publicId: String,
    ): Boolean = sessionsDao.deleteOfUser(userId, publicId).also { if (it) notifyEnded() }

    suspend fun endOthers(
        userId: UserId,
        keep: SessionId,
    ) {
        sessionsDao.deleteOthers(userId, keep)
        notifyEnded()
    }

    /** Has to be called after sessions were deleted elsewhere, to close their connections. */
    fun notifyEnded() = endings.update { it + 1 }

    /** Suspends until the session no longer exists. */
    suspend fun awaitEnd(id: SessionId) {
        endings.first { !sessionsDao.exists(id) }
    }
}
