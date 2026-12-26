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
package anystream.client.pairing

private const val PREFIX = "anystream-pair:"
private const val VERSION = "1"
private const val MAX_ADDRESSES = 4

/** 128 bits, as long codes are hard to scan from a distance. */
private val KEY_FORMAT = Regex("[A-Za-z0-9_-]{22}")
private val ADDRESS_FORMAT = Regex("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}")

/** What a device shows as a QR code while it waits for a phone. */
class NearbyPairingCode private constructor(
    /** Only known to those who see the code. The device ignores everybody else. */
    internal val secret: String,
    /** Tells which key signs the answers. Others who have seen the code can't answer for the device. */
    internal val keyId: String,
    internal val port: Int,
    internal val addresses: List<String>,
) {
    override fun toString(): String = "$PREFIX$VERSION:$secret:$keyId:$port:${addresses.joinToString(",")}"

    companion object {
        /** Null without an address in a local network. */
        internal fun of(
            secret: String,
            keyId: String,
            port: Int,
            addresses: List<String>,
        ): NearbyPairingCode? {
            val local = addresses.filter(::isLocalAddress).distinct().take(MAX_ADDRESSES)
            return if (local.isEmpty()) null else NearbyPairingCode(secret, keyId, port, local)
        }

        /** Other codes come from a server, which knows the device already. */
        fun isNearby(text: String): Boolean = text.startsWith(PREFIX)

        /**
         * Null when it isn't valid or from a newer version. Codes with addresses outside of local networks aren't valid, so the
         * picture of one can't make a phone sign in a device somewhere else.
         */
        fun parse(text: String): NearbyPairingCode? {
            val parts = text.removePrefix(PREFIX).split(':')
            if (!isNearby(text) || parts.size != 5 || parts[0] != VERSION || !KEY_FORMAT.matches(parts[1])) return null
            if (!KEY_FORMAT.matches(parts[2])) return null
            val port = parts[3].toIntOrNull()?.takeIf { it in 1024..65535 } ?: return null
            val addresses = parts[4].split(',')
            if (addresses.size > MAX_ADDRESSES || !addresses.all(::isLocalAddress)) return null
            return NearbyPairingCode(parts[1], parts[2], port, addresses)
        }
    }
}

/** Whether it is one of the IPv4 addresses that are never used in the internet. */
internal fun isLocalAddress(address: String): Boolean {
    if (!ADDRESS_FORMAT.matches(address)) return false
    val (first, second) = address.split('.').map(String::toInt).also { parts -> if (parts.any { it > 255 }) return false }
    return when (first) {
        10 -> true
        172 -> second in 16..31
        192 -> second == 168
        169 -> second == 254
        else -> false
    }
}
