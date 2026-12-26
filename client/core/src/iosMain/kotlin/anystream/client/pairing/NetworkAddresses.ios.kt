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

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.getnameinfo
import platform.posix.sockaddr

/** The IPv4 addresses of this device. */
@OptIn(ExperimentalForeignApi::class)
internal fun findNetworkAddresses(): List<String> =
    memScoped {
        val networks = alloc<CPointerVar<ifaddrs>>()
        if (getifaddrs(networks.ptr) != 0) return emptyList()
        try {
            generateSequence(networks.value) { it.pointed.ifa_next }
                .mapNotNull { network -> network.pointed.ifa_addr?.let(::readAddress) }
                .toList()
        } finally {
            freeifaddrs(networks.value)
        }
    }

@OptIn(ExperimentalForeignApi::class)
private fun readAddress(address: CPointer<sockaddr>): String? =
    memScoped {
        if (address.pointed.sa_family.toInt() != AF_INET) return null
        val host = allocArray<ByteVar>(NI_MAXHOST)
        val result = getnameinfo(address, address.pointed.sa_len.convert(), host, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST)
        host.toKString().takeIf { result == 0 }
    }
