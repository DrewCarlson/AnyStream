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

import anystream.di.ServerScope
import anystream.models.UserId
import anystream.util.ClientAddress
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val IPV6_NETWORK_GROUPS = 4

private val USER_LIMIT = AttemptLimit(attempts = 10, interval = 1.minutes)

/** For all users of a public address together. A family shares one, so it gets more attempts than one of its users. */
private val ADDRESS_LIMIT = AttemptLimit(attempts = 50, interval = 10.seconds)

/**
 * For one user through one computer that could invent the addresses it sends. It also lets the visitors of a proxy
 * keep each other out, so it isn't used once the proxies are configured.
 */
private val FORWARDED_LIMIT = AttemptLimit(attempts = 50, interval = 20.seconds)

/** So that nobody can try all names. */
private val SEARCH_LIMIT = AttemptLimit(attempts = 20, interval = 3.seconds)

/** Allows [attempts] at once, and gives one back every [interval]. */
private class AttemptLimit(
    val attempts: Int,
    val interval: Duration,
)

/** What attempts are counted for, null stands for all. */
private data class AttemptKey(
    val forwardedBy: String? = null,
    val address: String? = null,
    val user: String? = null,
)

/**
 * Slows down guessing passwords, PINs and codes. Attempts are counted for the address they come from,
 * so others can't use up those of a user who logs in from somewhere else.
 */
@SingleIn(ServerScope::class)
class LoginThrottle(
    private val timeSource: TimeSource.WithComparableMarks,
    private val maxEntries: Int,
) {
    @Inject
    constructor() : this(TimeSource.Monotonic, maxEntries = 10_000)

    /** When a key has all its attempts back. */
    private val restoredAt = HashMap<AttemptKey, ComparableTimeMark>()

    /**
     * Counts an attempt before its password is checked, so many at once don't get around the limit.
     * Returns how long to wait when it isn't allowed.
     */
    fun start(
        username: String,
        client: ClientAddress,
    ): Duration? = start(mapOf(userKey(username, client) to USER_LIMIT) + sharedLimits(username, client))

    /** Takes back what [start] counted, the user also gets their previous attempts back. */
    @Synchronized
    fun succeed(
        username: String,
        client: ClientAddress,
    ) {
        restoredAt.remove(userKey(username, client))
        sharedLimits(username, client).forEach { (key, limit) ->
            restoredAt.computeIfPresent(key) { _, mark -> mark - limit.interval }
        }
    }

    /** Like [start] for a user who is logged in. Logins don't count, so others can't use up the attempts. */
    fun startPasswordChange(userId: UserId): Duration? = start(mapOf(AttemptKey(user = userId.value) to USER_LIMIT))

    @Synchronized
    fun succeedPasswordChange(userId: UserId) {
        restoredAt.remove(AttemptKey(user = userId.value))
    }

    /**
     * Like [start] for the PIN of a profile. A PIN is short, so its attempts are counted for all addresses together. Only
     * those who already use the household can make some, and signing in with the password still works.
     */
    fun startPin(userId: UserId): Duration? = start(mapOf(pinKey(userId) to USER_LIMIT))

    @Synchronized
    fun succeedPin(userId: UserId) {
        restoredAt.remove(pinKey(userId))
    }

    /**
     * Like [start] for the code after a correct password. A code is short, so its attempts are counted for all addresses
     * together, and only those who know the password can make some.
     */
    fun startCode(userId: UserId): Duration? = start(mapOf(codeKey(userId) to USER_LIMIT))

    @Synchronized
    fun succeedCode(userId: UserId) {
        restoredAt.remove(codeKey(userId))
    }

    /**
     * Like [start] for creating an account with an invite, as the answer tells whether a username is taken. Those whose
     * address says nothing are counted by their [invite].
     */
    fun startSignup(
        invite: String,
        client: ClientAddress,
    ): Duration? = start(mapOf(signupKey(invite, client) to ADDRESS_LIMIT))

    /** Gives back the attempt, as many can join with the same invite. */
    @Synchronized
    fun succeedSignup(
        invite: String,
        client: ClientAddress,
    ) {
        restoredAt.computeIfPresent(signupKey(invite, client)) { _, mark -> mark - ADDRESS_LIMIT.interval }
    }

    /** For looking for other users. Each search counts. */
    fun startUserSearch(userId: UserId): Duration? = start(mapOf(AttemptKey(user = "${userId.value}/search") to SEARCH_LIMIT))

    private fun signupKey(
        invite: String,
        client: ClientAddress,
    ) = if (client.isShared || client.canBeInvented) AttemptKey(user = "$invite/invite") else addressKey(client).copy(user = "/signup")

    private fun codeKey(userId: UserId) = AttemptKey(user = "${userId.value}/code")

    private fun pinKey(userId: UserId) = AttemptKey(user = "${userId.value}/pin")

    @Synchronized
    private fun start(limits: Map<AttemptKey, AttemptLimit>): Duration? {
        val now = timeSource.markNow()
        val wait = limits.maxOf { (key, limit) -> usedTime(key, now) - limit.interval * (limit.attempts - 1) }
        if (wait > ZERO) return wait
        limits.forEach { (key, limit) -> restoredAt[key] = now + usedTime(key, now) + limit.interval }
        if (restoredAt.size > maxEntries) removeEntries(now)
        return null
    }

    private fun usedTime(
        key: AttemptKey,
        now: ComparableTimeMark,
    ): Duration = restoredAt[key]?.minus(now)?.coerceAtLeast(ZERO) ?: ZERO

    /** Keeps those who tried the most. */
    private fun removeEntries(now: ComparableTimeMark) {
        restoredAt.values.removeIf { it <= now }
        if (restoredAt.size <= maxEntries) return
        restoredAt.entries
            .sortedBy { it.value }
            .take(restoredAt.size - maxEntries * 9 / 10)
            .map { it.key }
            .forEach(restoredAt::remove)
    }

    private fun userKey(
        username: String,
        client: ClientAddress,
    ) = addressKey(client).copy(user = username)

    private fun sharedLimits(
        username: String,
        client: ClientAddress,
    ): Map<AttemptKey, AttemptLimit> =
        buildMap {
            // One visitor could keep out all others who have the same address.
            if (!client.isShared) put(addressKey(client), ADDRESS_LIMIT)
            if (client.canBeInvented) put(AttemptKey(client.forwardedBy, user = username), FORWARDED_LIMIT)
        }

    /** The proxy keeps its whole address, as other computers at home are in its network. */
    private fun addressKey(client: ClientAddress) = AttemptKey(client.forwardedBy, client.address.toNetwork())

    /** One customer of a provider can use all IPv6 addresses of a network. */
    private fun String.toNetwork(): String = if (':' in this) split(':').take(IPV6_NETWORK_GROUPS).joinToString(":") else this
}
