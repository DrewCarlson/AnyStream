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
package anystream.client

import anystream.models.Permission
import anystream.models.UserPublic
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val SESSION_KEY = "SESSION"
private const val TOKEN_KEY = "SESSION_TOKEN"
private const val PERMISSIONS_KEY = "PERMISSIONS_KEY"
private const val USER_KEY = "USER_KEY"
private const val SERVER_URL_KEY = "SERVER_URL_KEY"
private const val REPLACING_SINCE_KEY = "REPLACING_SINCE"

/** In case the app or tab that replaces the session is closed before it knows the next one. */
private val REPLACING_TIMEOUT = 1.minutes

interface SessionDataStore {
    fun write(
        key: String,
        value: String,
    )

    fun read(key: String): String?

    fun remove(key: String)

    companion object : SessionDataStore {
        private val data = mutableMapOf<String, String>()

        override fun read(key: String): String? = data[key]

        override fun write(
            key: String,
            value: String,
        ) {
            data[key] = value
        }

        override fun remove(key: String) {
            data.remove(key)
        }
    }
}

/** Stored as one value, so it is always the token of the user. */
@Serializable
private data class StoredSession(
    val token: String? = null,
    val user: UserPublic? = null,
    val permissions: Set<Permission>? = null,
) {
    /** The app was closed while the user signed in, or couldn't read who that is. */
    val isUnfinished: Boolean get() = token != null && user == null
}

class SessionManager(
    internal val dataStore: SessionDataStore,
) {
    private val session = MutableStateFlow((readSession() ?: readFormerSession())?.takeUnless { it.isUnfinished } ?: StoredSession())

    /** The last token that the server didn't know. */
    @Volatile
    private var unknownToken: String? = null

    val userFlow: Flow<UserPublic?> = session.map { it.user }.distinctUntilChanged()
    val tokenFlow: Flow<String?> = session.map { it.token }.distinctUntilChanged()
    val permissionsFlow: Flow<Set<Permission>?> = session.map { it.permissions }.distinctUntilChanged()

    /** The user and what they can do, which always belong together. */
    val loginFlow: Flow<Pair<UserPublic, Set<Permission>>?> = session
        .map { (_, user, permissions) -> if (user != null && permissions != null) user to permissions else null }
        .distinctUntilChanged()

    private fun readSession(): StoredSession? =
        dataStore.read(SESSION_KEY)?.let { runCatching { json.decodeFromString<StoredSession>(it) }.getOrNull() }

    /** Older versions stored each value by itself. */
    private fun readFormerSession(): StoredSession? {
        val token = dataStore.read(TOKEN_KEY) ?: return null
        val session = runCatching {
            StoredSession(
                token = token,
                user = dataStore.read(USER_KEY)?.let { json.decodeFromString(it) },
                permissions = dataStore.read(PERMISSIONS_KEY)?.let { json.decodeFromString(it) },
            )
        }.getOrNull()
        if (session != null) dataStore.write(SESSION_KEY, json.encodeToString(session))
        listOf(TOKEN_KEY, USER_KEY, PERMISSIONS_KEY).forEach(dataStore::remove)
        return session
    }

    /** Several threads can change it. The last one to finish stores what is current then. */
    private fun store() {
        do {
            val stored = session.value
            if (stored == StoredSession()) {
                dataStore.remove(SESSION_KEY)
            } else {
                dataStore.write(SESSION_KEY, json.encodeToString(stored))
            }
        } while (session.value != stored)
    }

    fun writeServerUrl(serverUrl: String) {
        dataStore.write(SERVER_URL_KEY, serverUrl)
    }

    fun writeUser(user: UserPublic) {
        session.update { it.copy(user = user) }
        store()
    }

    fun writeToken(token: String) {
        session.update { it.copy(token = token) }
        store()
    }

    /** Does nothing when [previous] isn't the current token any more, for example as another profile is used now. */
    internal fun replaceToken(
        previous: String?,
        token: String,
    ) {
        session.update { if (it.token == previous) it.copy(token = token) else it }
        store()
    }

    fun writePermissions(permissions: Set<Permission>) {
        session.update { it.copy(permissions = permissions) }
        store()
    }

    /** Changes to another user in one step, so nothing is requested or shown for a mix of both. */
    fun replace(
        token: String,
        user: UserPublic,
        permissions: Set<Permission>,
    ) {
        session.value = StoredSession(token, user, permissions)
        store()
    }

    /** Shows a changed name or color of the current user. */
    internal fun updateUser(user: UserPublic) {
        val current = session.value
        if (current.user?.id == user.id && session.compareAndSet(current, current.copy(user = user))) store()
    }

    fun fetchServerUrl(): String? = dataStore.read(SERVER_URL_KEY)

    fun fetchUser(): UserPublic? = session.value.user

    fun fetchToken(): String? = session.value.token

    fun fetchPermissions(): Set<Permission>? = session.value.permissions

    /** Takes over what another tab of the browser has stored. */
    fun reload() {
        session.value = readSession() ?: StoredSession()
        unknownToken?.let(::expire)
    }

    /**
     * Runs [request], which asks the server for the session of another user. The server ends the session before, and only
     * then sends the next one. Until it is here, nobody is signed out because of the old token. That also applies to
     * other tabs of the browser, which would delete the stored session.
     */
    internal suspend fun <T> replacing(request: suspend () -> T): T {
        dataStore.write(REPLACING_SINCE_KEY, "${Clock.System.now().toEpochMilliseconds()}")
        try {
            return request()
        } finally {
            dataStore.remove(REPLACING_SINCE_KEY)
            unknownToken?.let(::expire)
        }
    }

    private fun isReplacing(): Boolean {
        val since = dataStore.read(REPLACING_SINCE_KEY)?.toLongOrNull() ?: return false
        return Clock.System.now() - Instant.fromEpochMilliseconds(since) in Duration.ZERO..REPLACING_TIMEOUT
    }

    /** The server doesn't know [token] any more. Another tab of the browser may have replaced it. */
    internal fun expire(token: String) {
        val current = session.value
        if (current.token != token) return
        // Before the check, so the end of [replacing] can't miss it.
        unknownToken = token
        if (isReplacing()) return
        val next = readSession()?.takeIf { it.token != token } ?: StoredSession()
        if (session.compareAndSet(current, next)) store()
    }

    fun clear() {
        session.value = StoredSession()
        store()
    }
}
