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

import anystream.models.ServerAnnouncement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceListener
import kotlin.random.Random

/** @param findAddresses one address of each network to search. */
internal class JmDnsServerDiscovery(
    private val findAddresses: () -> List<InetAddress> = ::findNetworkAddresses,
) : ServerDiscovery {
    override fun servers(): Flow<List<DiscoveredServer>> =
        callbackFlow {
            val found = mutableMapOf<Pair<InetAddress, String>, FoundServer>()

            /** Each network has its own thread, and an older list must not come last. */
            fun update(
                service: Pair<InetAddress, String>,
                server: FoundServer?,
            ) = synchronized(found) {
                if (server == null) found.remove(service) else found[service] = server
                trySend(found.values.toServers())
            }

            fun search(address: InetAddress): JmDNS? =
                try {
                    val responder = JmDNS.create(address, "anystream-app-${Random.nextInt().toUInt().toString(36)}")
                    val listener = object : ServiceListener {
                        override fun serviceAdded(event: ServiceEvent) {
                            // Waits as short as possible, the answer goes to the listener.
                            responder.requestServiceInfo(event.type, event.name, 1L)
                        }

                        override fun serviceResolved(event: ServiceEvent) {
                            val info = event.info
                            val hosts = info.inetAddresses.mapNotNull { it.hostAddress }
                            val server = readAnnouncement(event.name, info.port, hosts, readTextRecord(info.textBytes))
                            update(address to event.name, server)
                        }

                        override fun serviceRemoved(event: ServiceEvent) {
                            update(address to event.name, null)
                        }
                    }
                    responder.addServiceListener("${ServerAnnouncement.SERVICE_TYPE}.local.", listener)
                    responder
                } catch (e: IOException) {
                    println("[discovery] can't search from $address: $e")
                    null
                }

            val responders = try {
                findAddresses().mapNotNull(::search)
            } catch (e: IOException) {
                println("[discovery] the networks are unknown: $e")
                emptyList()
            }
            awaitClose { responders.forEach(JmDNS::close) }
        }.conflate()
            .flowOn(Dispatchers.IO)
}

private fun findNetworkAddresses(): List<InetAddress> =
    NetworkInterface
        .getNetworkInterfaces()
        .asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && it.supportsMulticast() }
        .mapNotNull { network ->
            val addresses = network.inetAddresses.toList()
            addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull { !it.isLinkLocalAddress }
        }.toList()
