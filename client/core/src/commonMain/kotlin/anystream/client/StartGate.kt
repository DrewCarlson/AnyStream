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
package anystream.client

import anystream.models.UserId
import anystream.models.api.Profile
import dev.whyoleg.cryptography.BinarySize.Companion.bytes
import dev.whyoleg.cryptography.CryptographyAlgorithmId
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.Digest
import dev.whyoleg.cryptography.algorithms.PBKDF2
import dev.whyoleg.cryptography.algorithms.SHA1
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val HOUSEHOLD_KEY = "KNOWN_HOUSEHOLD"
private const val SALT_BYTES = 16
private const val HASH_BYTES = 32
private const val ROUNDS = 120_000

/** After this many wrong PINs the first of [WAITS] starts, and each further one leads to the next. */
private const val FREE_TRIES = 4

/** Then only the server can check another one, as the clock of the device could be used to get around [WAITS]. */
private const val MAX_TRIES = 20
private val WAITS = listOf(30.seconds, 1.minutes, 5.minutes, 15.minutes, 1.hours)

/** What is asked when the app starts, before it shows or plays anything of the user. */
enum class StartGate {
    /** The user signed in, chose their profile or entered their PIN since the app was started. */
    PASSED,

    /** Nothing has to be asked, as far as this device knows. */
    NOT_NEEDED,

    /** Several people use this device, and the last one has no PIN. */
    CHOOSE,

    PIN,

    /** Only the server can tell whether there is a PIN. */
    UNKNOWN,
    ;

    val isOpen: Boolean get() = this == PASSED || this == NOT_NEEDED

    /** Then nothing can be started by other means either, like the keys of headphones. */
    val isLocked: Boolean get() = this == PIN || this == UNKNOWN
}

/** What this device knows without the server about the people who use it. */
@ConsistentCopyVisibility
@Serializable
data class KnownHousehold internal constructor(
    /** Who is signed in. */
    val userId: UserId,
    /** Empty for servers without profiles. */
    val profiles: List<Profile> = emptyList(),
    /** Only matters without other profiles. */
    val asksForPin: Boolean = true,
    internal val pin: StoredPin? = null,
) {
    val own: Profile? get() = profiles.find { it.user.id == userId }

    /** Whether the user can choose if their PIN is needed at the start. */
    val canChoose: Boolean get() = own?.hasPin == true && profiles.size == 1

    internal val gate: StartGate
        get() = when {
            own?.hasPin == true && (profiles.size > 1 || asksForPin) -> StartGate.PIN
            profiles.size > 1 -> StartGate.CHOOSE
            else -> StartGate.NOT_NEEDED
        }
}

/** Only checks a PIN, which can't be read from it. */
@Serializable
internal data class StoredPin(
    val salt: String,
    val hash: String,
    val rounds: Int,
    val isSha1: Boolean,
    /** Of the PIN on the server, see [Profile.pinVersion]. Null for older servers. */
    val version: String?,
    val wrongCount: Int = 0,
    val lastWrongAt: Instant? = null,
) {
    fun wait(now: Instant): Duration {
        val last = lastWrongAt ?: return Duration.ZERO
        if (wrongCount <= FREE_TRIES) return Duration.ZERO
        val wait = WAITS[(wrongCount - FREE_TRIES - 1).coerceAtMost(WAITS.lastIndex)]
        // A clock that was set back doesn't make it shorter.
        return (wait - (now - last)).coerceIn(Duration.ZERO, wait)
    }

    suspend fun matches(pin: String): Boolean = Base64.encode(pin.derive(Base64.decode(salt), rounds, isSha1)) == hash

    companion object {
        /** Null where the system can't do it. */
        suspend fun of(
            pin: String,
            version: String?,
            rounds: Int = ROUNDS,
        ): StoredPin? {
            val salt = CryptographyRandom.nextBytes(SALT_BYTES)
            // Older versions of Android only know SHA-1.
            return listOf(false, true).firstNotNullOfOrNull { isSha1 ->
                try {
                    val hash = pin.derive(salt, rounds, isSha1)
                    StoredPin(Base64.encode(salt), Base64.encode(hash), rounds, isSha1, version)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }
}

@OptIn(DelicateCryptographyApi::class)
private suspend fun String.derive(
    salt: ByteArray,
    rounds: Int,
    isSha1: Boolean,
): ByteArray =
    withContext(Dispatchers.Default) {
        val digest: CryptographyAlgorithmId<Digest> = if (isSha1) SHA1 else SHA256
        CryptographyProvider.Default
            .get(PBKDF2)
            .secretDerivation(digest, rounds, HASH_BYTES.bytes, salt)
            .deriveSecretToByteArray(encodeToByteArray())
    }

internal sealed class PinCheck {
    data object Right : PinCheck()

    data object Wrong : PinCheck()

    /** This device can't check it, as it was never entered here or has changed. */
    data object Unknown : PinCheck()

    data class Wait(
        val duration: Duration,
    ) : PinCheck()
}

/** Keeps [KnownHousehold] on this device as long as the user is signed in. */
internal class HouseholdStore(
    private val dataStore: SessionDataStore,
    private val clock: Clock = Clock.System,
) {
    private val _household = MutableStateFlow(read())
    val household: StateFlow<KnownHousehold?> = _household.asStateFlow()

    fun of(userId: UserId): KnownHousehold? = _household.value?.takeIf { it.userId == userId }

    fun update(
        userId: UserId,
        profiles: List<Profile>,
    ) = change { known ->
        val current = known?.takeIf { it.userId == userId } ?: KnownHousehold(userId)
        val next = current.copy(profiles = profiles.map { Profile(it.user, it.hasPin, pinVersion = it.pinVersion) })
        val own = next.own
        next.copy(
            // A new PIN is asked again, also when the question was turned off for one that was removed since.
            asksForPin = next.asksForPin || own?.hasPin != true,
            pin = next.pin?.takeIf { own?.hasPin == true && it.version == own.pinVersion },
        )
    }

    /** The same people use this device after a switch, but another PIN is needed. */
    fun moveTo(userId: UserId) =
        change { known ->
            known?.let { if (it.userId == userId) it else it.copy(userId = userId, asksForPin = true, pin = null) }
        }

    fun setAsksForPin(asks: Boolean) = change { it?.copy(asksForPin = asks) }

    /** @param pin that the server has just accepted. */
    suspend fun remember(
        userId: UserId,
        pin: String,
    ) {
        // Browsers save nothing to watch without the server.
        if (dataStore.isBrowser) return
        val own = of(userId)?.own?.takeIf { it.hasPin } ?: return
        val stored = StoredPin.of(pin, own.pinVersion)
        change { known ->
            val current = known?.takeIf { it.userId == userId }?.own
            if (current?.hasPin == true && current.pinVersion == own.pinVersion) known.copy(pin = stored) else known
        }
    }

    /** @param pin that the server has just refused. Older servers don't tell otherwise that the PIN has changed. */
    suspend fun forget(
        userId: UserId,
        pin: String,
    ) {
        val stored = of(userId)?.pin?.takeIf { it.version == null } ?: return
        if (stored.matches(pin)) change { if (it?.pin?.hash == stored.hash) it.copy(pin = null) else it }
    }

    /** Without the server. */
    suspend fun check(
        userId: UserId,
        pin: String,
    ): PinCheck {
        val stored = of(userId)?.pin?.takeIf { it.wrongCount < MAX_TRIES } ?: return PinCheck.Unknown
        val now = clock.now()
        val wait = stored.wait(now)
        if (wait > Duration.ZERO) {
            // The clock was ahead then. The wait starts again, but only once.
            if (stored.lastWrongAt != null && stored.lastWrongAt > now) change { it?.withPin(stored.copy(lastWrongAt = now)) }
            return PinCheck.Wait(wait)
        }
        // Counted before, so that closing the app meanwhile doesn't give another try.
        change { it?.withPin(stored.copy(wrongCount = stored.wrongCount + 1, lastWrongAt = now)) }
        val isRight = try {
            stored.matches(pin)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return PinCheck.Unknown
        }
        if (!isRight) return PinCheck.Wrong
        change { it?.withPin(stored.copy(wrongCount = 0, lastWrongAt = null)) }
        return PinCheck.Right
    }

    fun clear() = change { null }

    /** Takes over what another tab of the browser has stored. */
    fun reload() {
        _household.value = read()
    }

    private fun KnownHousehold.withPin(next: StoredPin) = if (pin?.hash == next.hash) copy(pin = next) else this

    private fun read(): KnownHousehold? = dataStore.readJson<KnownHousehold>(HOUSEHOLD_KEY)

    private fun change(transform: (KnownHousehold?) -> KnownHousehold?) {
        _household.update(transform)
        do {
            val stored = _household.value
            if (stored == null) dataStore.remove(HOUSEHOLD_KEY) else dataStore.write(HOUSEHOLD_KEY, json.encodeToString(stored))
        } while (_household.value != stored)
    }
}
