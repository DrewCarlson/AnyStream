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
package anystream.service.dlna

import anystream.config.AnyStreamConfig
import anystream.di.ServerScope
import anystream.util.ClientAddress
import anystream.util.HomeNetwork
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.jooq.exception.DataAccessException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.StandardSocketOptions
import java.util.UUID
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val SSDP_PORT = 1900
private const val MAX_AGE_SECONDS = 1800
private const val SERVER_NAME = "AnyStream UPnP/1.0 DLNADOC/1.50"
private const val ROOT_DEVICE = "upnp:rootdevice"

private val CHECK_INTERVAL = 5.seconds
private val RETRY_INTERVAL = 5.minutes

/** Often enough that TVs don't forget the server when messages get lost. */
private val ANNOUNCE_INTERVAL = 10.minutes
private const val FIRST_ANNOUNCEMENTS = 3
private const val RECEIVE_TIMEOUT_MS = 500

/** TVs wait for a few seconds, and everyone in the network can ask. */
private const val MAX_ANSWER_DELAY_SECONDS = 3
private const val MAX_PENDING_ANSWERS = 50
private const val MAX_MESSAGE_SIZE = 2048
private const val TIME_TO_LIVE = 4

/** Lets TVs in the home network find this server, as long as that is turned on. */
@SingleIn(ServerScope::class)
class SsdpServer(
    private val config: AnyStreamConfig,
    private val settings: DlnaSettings,
    private val device: DlnaDevice,
    private val homeNetwork: HomeNetwork,
    private val streams: DlnaStreams,
    port: Int,
) {
    @Inject
    constructor(
        config: AnyStreamConfig,
        settings: DlnaSettings,
        device: DlnaDevice,
        homeNetwork: HomeNetwork,
        streams: DlnaStreams,
    ) : this(config, settings, device, homeNetwork, streams, SSDP_PORT)

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val group = InetSocketAddress("239.255.255.250", port)

    suspend fun run() {
        flow {
            while (true) {
                emit(findAddresses())
                delay(CHECK_INTERVAL)
            }
        }.distinctUntilChanged().collectLatest { addresses ->
            while (addresses.isNotEmpty()) {
                try {
                    serve(addresses)
                } catch (e: IOException) {
                    logger.warn("TVs can't find this server, maybe another one uses port ${group.port}", e)
                    delay(RETRY_INTERVAL)
                }
            }
        }
    }

    /** Where TVs can reach this server, empty while it is turned off. */
    private suspend fun findAddresses(): List<InetAddress> =
        try {
            val viewer = settings.findViewer()
            streams.closeOthers(viewer?.id)
            if (viewer == null) emptyList() else findLocalAddresses().filter { homeNetwork.isAtHome(ClientAddress(it.hostAddress)) }
        } catch (e: IOException) {
            logger.warn("Failed to find the network", e)
            emptyList()
        } catch (e: DataAccessException) {
            logger.warn("Failed to read the settings for TVs", e)
            emptyList()
        }

    private suspend fun findLocalAddresses(): List<InetAddress> =
        withContext(Dispatchers.IO) {
            val host = InetAddress.getByName(config.host)
            NetworkInterface
                .getNetworkInterfaces()
                .toList()
                .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
                .flatMap { it.inetAddresses.toList() }
                .filter { it is Inet4Address && (host.isAnyLocalAddress || it == host) }
        }

    /** Announces the server at [addresses] and answers TVs that search for it, until it is cancelled. */
    internal suspend fun serve(addresses: List<InetAddress>): Unit =
        withContext(Dispatchers.IO) {
            openSocket(addresses).use { socket ->
                try {
                    coroutineScope {
                        launch {
                            repeat(FIRST_ANNOUNCEMENTS) {
                                announce(addresses, isAlive = true)
                                delay(1.seconds)
                            }
                            while (true) {
                                delay(ANNOUNCE_INTERVAL)
                                announce(addresses, isAlive = true)
                            }
                        }
                        answerSearches(socket)
                    }
                } finally {
                    announce(addresses, isAlive = false)
                }
            }
        }

    private fun openSocket(addresses: List<InetAddress>): MulticastSocket {
        val socket = MulticastSocket(null as SocketAddress?)
        try {
            // Other programs on this computer can wait for searches too.
            socket.reuseAddress = true
            if (StandardSocketOptions.SO_REUSEPORT in socket.supportedOptions()) {
                socket.setOption(StandardSocketOptions.SO_REUSEPORT, true)
            }
            socket.soTimeout = RECEIVE_TIMEOUT_MS
            socket.bind(InetSocketAddress(group.port))
            addresses.forEach { address ->
                try {
                    socket.joinGroup(group, NetworkInterface.getByInetAddress(address))
                } catch (e: IOException) {
                    logger.warn("Can't receive searches of TVs at ${address.hostAddress}", e)
                }
            }
            return socket
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    private fun announce(
        addresses: List<InetAddress>,
        isAlive: Boolean,
    ) {
        addresses.forEach { address ->
            try {
                val network = NetworkInterface.getByInetAddress(address) ?: return@forEach
                MulticastSocket(InetSocketAddress(address, 0)).use { socket ->
                    socket.networkInterface = network
                    socket.timeToLive = TIME_TO_LIVE
                    createAnnouncements(device.id, descriptionUrl(address), isAlive).forEach { message ->
                        val bytes = message.toByteArray()
                        socket.send(DatagramPacket(bytes, bytes.size, group))
                    }
                }
            } catch (e: IOException) {
                logger.debug("Failed to announce the server at {}", address.hostAddress, e)
            }
        }
    }

    private suspend fun answerSearches(socket: DatagramSocket) =
        coroutineScope {
            val pending = Semaphore(MAX_PENDING_ANSWERS)
            val buffer = ByteArray(MAX_MESSAGE_SIZE)
            while (isActive) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val search = parseSearch(String(packet.data, 0, packet.length)) ?: continue
                val sender = packet.socketAddress as InetSocketAddress
                if (!pending.tryAcquire()) continue
                launch {
                    try {
                        answer(search, sender, socket)
                    } catch (e: IOException) {
                        logger.debug("Failed to answer {}", sender, e)
                    } catch (e: DataAccessException) {
                        logger.warn("Failed to read the home network", e)
                    } finally {
                        pending.release()
                    }
                }
            }
        }

    private suspend fun answer(
        search: SsdpSearch,
        sender: InetSocketAddress,
        socket: DatagramSocket,
    ) {
        if (!homeNetwork.isAtHome(ClientAddress(sender.address.hostAddress))) return
        val answers = createAnswers(search, device.id) { descriptionUrl(findRouteTo(sender)) }
        delay(Random.nextInt(search.maxDelaySeconds * 1000 + 1).milliseconds)
        answers.forEach { answer ->
            val bytes = answer.toByteArray()
            socket.send(DatagramPacket(bytes, bytes.size, sender))
        }
    }

    /** The address of this computer in the network of [client]. Nothing is sent. */
    private fun findRouteTo(client: InetSocketAddress): InetAddress =
        DatagramSocket().use { socket ->
            socket.connect(client)
            socket.localAddress
        }

    private fun descriptionUrl(address: InetAddress): String = "http://${address.hostAddress}:${config.port}$DLNA_PATH/description.xml"
}

internal class SsdpSearch(
    val target: String,
    val maxDelaySeconds: Int,
)

/** Null when [message] is something else. */
internal fun parseSearch(message: String): SsdpSearch? {
    val lines = message.lines()
    if (!lines.first().startsWith("M-SEARCH * HTTP/1.")) return null
    val headers = lines.drop(1).associate { it.substringBefore(':').trim().uppercase() to it.substringAfter(':', "").trim() }
    if (headers["MAN"]?.trim('"') != "ssdp:discover") return null
    return SsdpSearch(
        target = headers["ST"] ?: return null,
        maxDelaySeconds = headers["MX"]?.toIntOrNull()?.coerceIn(0, MAX_ANSWER_DELAY_SECONDS) ?: 1,
    )
}

/** Everything that TVs can search for. */
private fun targets(id: UUID): List<String> = listOf(ROOT_DEVICE, "uuid:$id", DEVICE_TYPE, CONTENT_DIRECTORY, CONNECTION_MANAGER)

private fun uniqueName(
    id: UUID,
    target: String,
): String = if (target == "uuid:$id") target else "uuid:$id::$target"

/** @param findUrl of the description, only called when there is an answer. */
internal fun createAnswers(
    search: SsdpSearch,
    id: UUID,
    findUrl: () -> String,
): List<String> {
    val targets = targets(id).filter { search.target == "ssdp:all" || search.target == it }
    if (targets.isEmpty()) return emptyList()
    val url = findUrl()
    return targets.map { target ->
        createMessage(
            "HTTP/1.1 200 OK",
            "CACHE-CONTROL: max-age=$MAX_AGE_SECONDS",
            "EXT:",
            "LOCATION: $url",
            "SERVER: $SERVER_NAME",
            "ST: $target",
            "USN: ${uniqueName(id, target)}",
        )
    }
}

internal fun createAnnouncements(
    id: UUID,
    url: String,
    isAlive: Boolean,
): List<String> =
    targets(id).map { target ->
        createMessage(
            "NOTIFY * HTTP/1.1",
            "HOST: 239.255.255.250:$SSDP_PORT",
            "CACHE-CONTROL: max-age=$MAX_AGE_SECONDS",
            "LOCATION: $url",
            "SERVER: $SERVER_NAME",
            "NT: $target",
            "NTS: ${if (isAlive) "ssdp:alive" else "ssdp:byebye"}",
            "USN: ${uniqueName(id, target)}",
        )
    }

private fun createMessage(vararg lines: String): String = lines.joinToString("\r\n", postfix = "\r\n\r\n")
