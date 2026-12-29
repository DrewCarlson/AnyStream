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

import anystream.data.UserLogin
import anystream.models.SessionId
import anystream.models.api.PairingDevice
import anystream.models.api.PairingMessage
import anystream.util.ClientAddress
import anystream.util.ClientDevice
import anystream.util.parseAddress
import anystream.util.parseNetwork
import anystream.util.secureRandom
import java.net.InetAddress
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val PAIRING_SECRET_BYTES = 28
private val PAIRING_TIMEOUT = 60.seconds

/** To read what is asked before a device is signed in. */
private val QUESTION_TIMEOUT = 2.minutes

private const val IPV4_BYTES = 4

/** The rest tells the devices of a network apart. */
private const val IPV6_NETWORK_BYTES = 8
private val PRIVATE_IPV4 = listOf("10.0.0.0/8", "192.168.0.0/16").mapNotNull(::parseNetwork)

/** The computer itself, containers, VPNs, and what a device can have in addition to another address. */
private val UNCERTAIN_NETWORKS =
    listOf("127.0.0.0/8", "172.16.0.0/12", "100.64.0.0/10", "169.254.0.0/16", "::1", "fc00::/7", "fe80::/10").mapNotNull(::parseNetwork)

/** @param sessionId of the device that approved the [login], it must not have been signed out until it is used. */
class PairingApproval(
    val login: UserLogin,
    val sessionId: SessionId,
)

/** The codes of devices waiting to be paired, and of paired devices that didn't create their session yet. */
class PairingCodes(
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    /** @param isScanned whether somebody is being asked about the device. */
    private class Entry(
        val message: PairingMessage,
        val device: ClientDevice? = null,
        val address: ClientAddress? = null,
        val isScanned: Boolean = false,
        val approval: PairingApproval? = null,
    )

    private val codes = ExpiringMap<Entry>(PAIRING_TIMEOUT, timeSource)

    /** @param address where the [device] is. */
    fun start(
        device: ClientDevice? = null,
        address: ClientAddress? = null,
    ): String {
        val code = UUID.randomUUID().toString().lowercase()
        codes.put(code, Entry(PairingMessage.Idle, device, address))
        return code
    }

    operator fun get(code: String): PairingMessage? = codes[code]?.message

    fun isScanned(code: String): Boolean = codes[code]?.isScanned == true

    /**
     * The device that waits for somebody to approve the code, null when it doesn't any more. The first time gives some more time to
     * decide.
     *
     * @param address where the one is who asks.
     */
    @Synchronized
    fun scan(
        code: String,
        address: ClientAddress,
    ): PairingDevice? {
        val entry = findWaiting(code) ?: return null
        if (!entry.isScanned) codes.put(code, Entry(entry.message, entry.device, entry.address, isScanned = true), QUESTION_TIMEOUT)
        return PairingDevice(
            name = entry.device?.name,
            client = entry.device?.client,
            isElsewhere = entry.address != null && areInOtherNetworks(entry.address, address),
        )
    }

    /** False when nobody waits for it any more, or somebody has decided before. */
    @Synchronized
    fun authorize(
        code: String,
        approval: PairingApproval,
    ): Boolean {
        findWaiting(code) ?: return false
        val message = PairingMessage.Authorized(
            pairingCode = code,
            secret = secureRandom.nextBytes(PAIRING_SECRET_BYTES).toHexString(),
            userId = approval.login.user.id.value,
        )
        codes.put(code, Entry(message, approval = approval))
        return true
    }

    /** False like for [authorize]. */
    @Synchronized
    fun decline(code: String): Boolean {
        findWaiting(code) ?: return false
        codes.put(code, Entry(PairingMessage.Declined))
        return true
    }

    /** A code can only be used once, also with a wrong [secret]. */
    @Synchronized
    fun redeem(
        code: String,
        secret: String,
    ): PairingApproval? {
        val entry = codes.remove(code) ?: return null
        return entry.approval?.takeIf { (entry.message as? PairingMessage.Authorized)?.secret == secret }
    }

    @Synchronized
    fun remove(code: String) {
        codes.remove(code)
    }

    private fun findWaiting(code: String): Entry? = codes[code]?.takeIf { it.message == PairingMessage.Idle }
}

/** Only when it is certain, as it is shown as a warning. */
internal fun areInOtherNetworks(
    first: ClientAddress,
    second: ClientAddress,
): Boolean {
    val addresses = listOf(first, second).map { client -> parseAddress(client.address).takeUnless { client.isProxy } ?: return false }
    val (one, other) = addresses.map(InetAddress::getAddress)
    // A device can have addresses of both kinds.
    if (one.size != other.size || addresses.any { address -> UNCERTAIN_NETWORKS.any { address in it } }) return false
    return if (one.size == IPV4_BYTES) {
        val (isPrivate, isOtherPrivate) = addresses.map { address -> PRIVATE_IPV4.any { address in it } }
        isPrivate != isOtherPrivate || (!isPrivate && !one.contentEquals(other))
    } else {
        !one.copyOf(IPV6_NETWORK_BYTES).contentEquals(other.copyOf(IPV6_NETWORK_BYTES))
    }
}
