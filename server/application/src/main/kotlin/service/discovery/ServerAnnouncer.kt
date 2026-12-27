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
package anystream.service.discovery

import anystream.config.AnyStreamConfig
import anystream.db.SettingsDao
import anystream.models.ServerAnnouncement
import anystream.settings.ServerSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** @param properties for the TXT record. */
data class AnnouncedServer(
    val name: String,
    val port: Int,
    val properties: Map<String, String>,
)

/** At one address, closing it tells the network that the server is gone. */
interface Announcement : AutoCloseable {
    val server: AnnouncedServer
    val hasFailed: Boolean
}

/**
 * Tells apps in the local network where the server is. The settings and addresses are read again after each [interval].
 *
 * @param announce blocks as long as it needs.
 */
class ServerAnnouncer(
    private val config: AnyStreamConfig,
    private val settings: SettingsDao,
    private val interval: Duration = 10.seconds,
    private val findAddresses: (host: String) -> List<InetAddress> = ::findNetworkAddresses,
    private val announce: (InetAddress, AnnouncedServer) -> Announcement = ::JmDnsAnnouncement,
) {
    private val log = LoggerFactory.getLogger(ServerAnnouncer::class.java)

    /** Apps recognize a server with several addresses by it. Another one after each start, so it doesn't identify a home. */
    private val id = Random.nextInt().toUInt().toString(36)
    private val announcements = mutableMapOf<InetAddress, Announcement>()

    /** What was logged already, as it is tried again and again. */
    private val problems = mutableSetOf<String>()

    /** Nothing that goes wrong here matters for the rest of the server. */
    suspend fun run() {
        withContext(Dispatchers.IO) {
            try {
                while (true) {
                    try {
                        update()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        report("The server can't be announced in the local network", e)
                    }
                    delay(interval)
                }
            } finally {
                close(announcements.toMap())
            }
        }
    }

    private suspend fun update() {
        val server = describeServer()
        val addresses = if (server == null) emptyList() else findAddresses(config.host)
        val ended = announcements.filter { (address, announcement) ->
            announcement.server != server || announcement.hasFailed || address !in addresses
        }
        close(ended)
        if (server == null) return
        (addresses.toSet() - announcements.keys).forEach { address ->
            try {
                announcements[address] = announce(address, server)
                log.info("Announced as '{}' at {}", server.name, address.hostAddress)
            } catch (e: Throwable) {
                report("The server can't be announced at ${address.hostAddress}", e)
            }
        }
    }

    /** @return null when it is switched off. */
    private suspend fun describeServer(): AnnouncedServer? {
        if (!settings.get(ServerSettings.AnnounceServer)) return null
        val name = ServerAnnouncement.cleanName(settings.get(ServerSettings.ServerName))
        val properties = buildMap {
            put(ServerAnnouncement.ID, id)
            put(ServerAnnouncement.NAME, name)
            put(ServerAnnouncement.PATH, "/")
            ServerAnnouncer::class.java.`package`
                ?.implementationVersion
                ?.let { put(ServerAnnouncement.VERSION, it.take(40)) }
            ServerAnnouncement.cleanUrl(config.baseUrl)?.let { put(ServerAnnouncement.PUBLIC_URL, it) }
        }
        return AnnouncedServer(name, config.port, properties)
    }

    /** At once, because each one waits until its goodbye was sent. Also when the server stops meanwhile. */
    private suspend fun close(ended: Map<InetAddress, Announcement>) {
        announcements -= ended.keys
        withContext(NonCancellable) {
            ended.forEach { (address, announcement) ->
                launch {
                    try {
                        announcement.close()
                    } catch (e: Exception) {
                        report("The announcement at ${address.hostAddress} didn't end properly", e)
                    }
                }
            }
        }
    }

    private fun report(
        problem: String,
        error: Throwable,
    ) {
        val isNew = synchronized(problems) { problems.add("$problem $error") }
        if (isNew) log.warn("{}: {}", problem, error.toString())
    }
}

/** With one responder for each address, so every network only learns the address that works there. */
private class JmDnsAnnouncement(
    address: InetAddress,
    override val server: AnnouncedServer,
) : Announcement {
    @Volatile
    override var hasFailed = false
        private set

    // Computers already use their own name, and two networks can turn out to be the same.
    private val responder = JmDNS.create(
        address,
        "anystream-${server.properties[ServerAnnouncement.ID]}-${address.hashCode().toUInt().toString(36)}",
    )

    init {
        try {
            responder.setDelegate { _, _ -> hasFailed = true }
            // Its labels are separated by dots, apps show the name in the properties.
            val instance = server.name.replace('.', ' ').replace('\\', ' ')
            val type = "${ServerAnnouncement.SERVICE_TYPE}.local."
            responder.registerService(ServiceInfo.create(type, instance, server.port, 0, 0, server.properties))
        } catch (e: Throwable) {
            responder.close()
            throw e
        }
    }

    override fun close() = responder.close()
}

/** Apps are never in the networks of containers and virtual machines on this computer. */
private val VIRTUAL_NETWORK = Regex("(docker|podman|veth|virbr|cni).*|br-[0-9a-f]{12}")

/** @return one address of each network that can be reached at [host], the address the server listens at. */
internal fun findNetworkAddresses(host: String): List<InetAddress> {
    val bound = InetAddress.getByName(host)
    if (bound.isLoopbackAddress) return emptyList()
    return NetworkInterface
        .getNetworkInterfaces()
        .asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && it.supportsMulticast() }
        .filterNot { VIRTUAL_NETWORK.matches(it.name) }
        .mapNotNull { network ->
            val addresses = network.inetAddresses.toList().filter { bound.isAnyLocalAddress || it == bound }
            addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull { !it.isLinkLocalAddress }
        }.toList()
}
