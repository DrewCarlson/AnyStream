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
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val SESSION_KEY = "SESSION"
private const val TOKEN_KEY = "SESSION_TOKEN"
private const val PERMISSIONS_KEY = "PERMISSIONS_KEY"
private const val USER_KEY = "USER_KEY"
private const val SERVER_URL_KEY = "SERVER_URL_KEY"
private const val REPLACING_SINCE_KEY = "REPLACING_SINCE"

/** In case the app or tab that replaces the session is closed before it knows the next one. */
private val REPLACING_TIMEOUT = 1.minutes

/** Then the user already does something with the app. */
private val CORRECTION_TIMEOUT = 15.seconds

interface SessionDataStore {
    fun write(
        key: String,
        value: String,
    )

    fun read(key: String): String?

    fun remove(key: String)

    /** Where a new page doesn't mean that the app was started again. */
    val isBrowser: Boolean get() = false

    /** Whose profile was opened since the browser was started, in any of its tabs. Always null for apps. */
    var openedBy: String?
        get() = null
        set(value) = Unit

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
    /** Belongs to the user, so that nothing is shown between the two. Never stored. */
    @Transient
    val gate: StartGate = StartGate.PASSED,
) {
    /** The app was closed while the user signed in, or couldn't read who that is. */
    val isUnfinished: Boolean get() = token != null && user == null
}

/** One value, as nothing of [user] may be shown for the [gate] of somebody else. */
data class SignedIn(
    val user: UserPublic,
    val permissions: Set<Permission>,
    val gate: StartGate,
)

class SessionManager(
    internal val dataStore: SessionDataStore,
) {
    internal val householdStore = HouseholdStore(dataStore)
    private val session = MutableStateFlow(
        (readSession() ?: readFormerSession())?.takeUnless { it.isUnfinished }?.withGate() ?: StoredSession(),
    )

    /** When the first screen was shown. */
    private var launchedAt: TimeMark? = null

    /** Whether the last user was chosen since the start, without an answer of the server. */
    @Volatile
    private var isChosen = false

    /** The last token that the server didn't know. */
    @Volatile
    private var unknownToken: String? = null

    val userFlow: Flow<UserPublic?> = session.map { it.user }.distinctUntilChanged()
    val tokenFlow: Flow<String?> = session.map { it.token }.distinctUntilChanged()
    val permissionsFlow: Flow<Set<Permission>?> = session.map { it.permissions }.distinctUntilChanged()

    /** What is asked before anything of the user is shown or played. */
    val gateFlow: Flow<StartGate> = session.map { it.gate }.distinctUntilChanged()

    /** Null while nobody is signed in. */
    val signedInFlow: Flow<SignedIn?> = session.map { it.toSignedIn() }.distinctUntilChanged()

    private fun StoredSession.toSignedIn() = if (user != null && permissions != null) SignedIn(user, permissions, gate) else null

    fun fetchSignedIn(): SignedIn? = session.value.toSignedIn()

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
            if (stored.token == null && stored.user == null && stored.permissions == null) {
                dataStore.remove(SESSION_KEY)
                householdStore.clear()
                dataStore.openedBy = null
            } else {
                // Other tabs read it as soon as the session changes.
                if (stored.gate == StartGate.PASSED && stored.user != null) dataStore.openedBy = stored.user.id.value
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

    fun fetchGate(): StartGate = session.value.gate

    private fun StoredSession.withGate(): StoredSession {
        val userId = user?.id ?: return this
        return copy(
            gate = when {
                dataStore.openedBy == userId.value -> StartGate.PASSED
                else -> householdStore.of(userId)?.gate ?: StartGate.UNKNOWN
            },
        )
    }

    /** The user has shown who they are, or doesn't have to. */
    internal fun pass(userId: UserId) {
        session.update { if (it.user?.id == userId) it.copy(gate = StartGate.PASSED) else it }
        store()
    }

    /** The user was chosen, but only this device says that they have no PIN. The first answer of the server can still ask for it. */
    internal fun passUnconfirmed(userId: UserId) {
        isChosen = true
        session.update { if (it.user?.id == userId && it.gate != StartGate.PASSED) it.copy(gate = StartGate.NOT_NEEDED) else it }
        store()
    }

    /** Has to be called when the first screen is shown. */
    internal fun onLaunched() {
        if (launchedAt == null) launchedAt = TimeSource.Monotonic.markNow()
    }

    /**
     * What the server knows about the people who use this device.
     *
     * Only the first answer since the start can still close the gate, in case it isn't what this device knew. Later than right
     * after the start it only does that for a PIN.
     */
    internal fun updateHousehold(
        userId: UserId,
        profiles: List<Profile>,
    ) {
        if (session.value.user?.id != userId) return
        householdStore.update(userId, profiles)
        val gate = householdStore.of(userId)?.gate ?: return
        val isLate = isChosen || launchedAt.let { it != null && it.elapsedNow() > CORRECTION_TIMEOUT }
        session.update {
            when {
                it.user?.id != userId || it.gate == StartGate.PASSED -> it

                gate == StartGate.NOT_NEEDED || (it.gate == StartGate.NOT_NEEDED && gate == StartGate.CHOOSE && isLate) -> it.copy(
                    gate = StartGate.PASSED,
                )

                else -> it.copy(gate = gate)
            }
        }
        store()
    }

    /** Takes over what another tab of the browser has stored. */
    fun reload() {
        val current = session.value
        val next = readSession() ?: StoredSession()
        householdStore.reload()
        session.value = if (next.user?.id == current.user?.id && current.gate.isOpen) next.copy(gate = current.gate) else next.withGate()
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
        val next = readSession()?.takeIf { it.token != token }?.withGate() ?: StoredSession()
        if (session.compareAndSet(current, next)) store()
    }

    fun clear() {
        session.value = StoredSession()
        store()
    }
}
