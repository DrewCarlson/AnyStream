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
package anystream.util

import anystream.config.AnyStreamConfig
import anystream.config.PRIVATE_NETWORKS
import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import org.slf4j.LoggerFactory
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean

/** Tell that there is a proxy, but not in a way that is supported who sent the request. */
private val OTHER_PROXY_HEADERS =
    listOf(HttpHeaders.XForwardedProto, HttpHeaders.XForwardedHost, "X-Real-IP", HttpHeaders.Forwarded, HttpHeaders.Via)

private val IPV6 = Regex("""[0-9A-Fa-f:][0-9A-Fa-f:.]*""")

/** Where a request comes from. */
data class ClientAddress(
    val address: String,
    /** The trusted computer that sent [address] in a header. */
    val forwardedBy: String? = null,
    /** Whether all visitors can have the same one, like behind a proxy that doesn't tell theirs or in Docker. */
    val isShared: Boolean = false,
    /** Whether [forwardedBy] is only trusted by default, so it can be any computer that invents addresses. */
    val canBeInvented: Boolean = false,
    /** Whether [address] is only that of a proxy, which isn't trusted or didn't tell who sent the request. */
    val isProxy: Boolean = false,
)

/** Knows the reverse proxies in front of the server. Everyone else can write what they want into the headers. */
@SingleIn(ServerScope::class)
@Inject
class TrustedProxies(
    config: AnyStreamConfig,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val networks = config.network.trustedProxies.map { text ->
        requireNotNull(parseNetwork(text)) { "'$text' in network.trusted_proxies isn't an address like 10.0.0.2 or range like 10.0.0.0/8" }
    }
    private val privateNetworks = PRIVATE_NETWORKS.mapNotNull(::parseNetwork)
    private val isDefault = config.network.trustedProxies == PRIVATE_NETWORKS

    // Anyone can cause the warnings, so each is only logged once.
    private val hasWarnedUntrusted = AtomicBoolean()
    private val hasWarnedMissing = AtomicBoolean()

    /** The address of the client, or of the first computer on the way to it that isn't a trusted proxy. */
    fun clientAddress(call: ApplicationCall): ClientAddress {
        val peer = call.request.local.remoteAddress
        warnAboutHeaders(peer, call.request.headers)
        return clientAddress(peer, call.request.headers)
    }

    internal fun clientAddress(
        peer: String,
        headers: Headers,
    ): ClientAddress {
        val address = clientAddress(peer, headers.getAll(HttpHeaders.XForwardedFor).orEmpty())
        val hasAddress = HttpHeaders.XForwardedFor in headers
        val isHidden = if (isTrusted(peer)) headers.hasOtherProxyHeader && !hasAddress else headers.hasOtherProxyHeader || hasAddress
        return if (isHidden) address.copy(isProxy = true) else address
    }

    private val Headers.hasOtherProxyHeader: Boolean get() = OTHER_PROXY_HEADERS.any { it in this }

    /** Every proxy appends whom it got the request from, so only the end of [forwardedFor] can be trusted. */
    internal fun clientAddress(
        peer: String,
        forwardedFor: List<String>,
    ): ClientAddress {
        val sender = parseAddress(peer) ?: return ClientAddress(peer)
        var client = sender
        val previous = forwardedFor.flatMap { it.split(',') }.asReversed().iterator()
        var isUnknown = false
        while (isTrusted(client) && previous.hasNext() && !isUnknown) {
            val next = parseAddress(previous.next())
            if (next == null) isUnknown = true else client = next
        }
        val isForwarded = client != sender
        return ClientAddress(
            address = client.hostAddress,
            forwardedBy = sender.hostAddress.takeIf { isForwarded },
            isShared = isTrusted(client) || privateNetworks.any { client in it },
            canBeInvented = isForwarded && isDefault,
            isProxy = isUnknown,
        )
    }

    /** A proxy that isn't set up correctly works in most places, so nobody would look for the reason. */
    internal fun warnAboutHeaders(
        peer: String,
        headers: Headers,
    ) {
        val hasAddress = HttpHeaders.XForwardedFor in headers
        val isProxy = isTrusted(peer)
        if (!isProxy && (hasAddress || headers.hasOtherProxyHeader) && hasWarnedUntrusted.compareAndSet(false, true)) {
            logger.warn(
                "Ignoring the proxy headers of {}. If this is your reverse proxy, " +
                    "add it to TRUSTED_PROXIES or network.trusted_proxies.",
                peer,
            )
        }
        if (isProxy && headers.hasOtherProxyHeader && !hasAddress && hasWarnedMissing.compareAndSet(false, true)) {
            logger.warn("The reverse proxy {} doesn't send X-Forwarded-For, so all its users share one address.", peer)
        }
    }

    /** The url the client used, without a path. */
    fun serverUrl(call: ApplicationCall): String {
        val local = call.request.local
        warnAboutHeaders(local.remoteAddress, call.request.headers)
        val peer = parseAddress(local.remoteAddress)
        val isForwarded = peer != null && isTrusted(peer)

        fun forwarded(name: String) =
            call.request
                .header(name)
                ?.takeIf { isForwarded }
                ?.substringBefore(',')
                ?.trim()
                ?.ifEmpty { null }
        val scheme = forwarded(HttpHeaders.XForwardedProto)?.lowercase()?.takeIf { it == "http" || it == "https" } ?: local.scheme
        val host = forwarded(HttpHeaders.XForwardedHost)
            ?: call.request.header(HttpHeaders.Host)
            ?: "${local.serverHost}:${local.serverPort}"
        val defaultPort = if (scheme == "https") "443" else "80"
        val port = host.substringAfterLast(']').substringAfter(':', "").ifEmpty { forwarded(HttpHeaders.XForwardedPort) }
        val name = if (host.startsWith('[')) host.substringBefore(']') + "]" else host.substringBefore(':')
        return if (port == null || port == defaultPort) "$scheme://$name" else "$scheme://$name:$port"
    }

    private fun isTrusted(peer: String): Boolean = parseAddress(peer)?.let(::isTrusted) == true

    private fun isTrusted(address: InetAddress): Boolean = networks.any { address in it }
}

/** An address, or all that start with the same bits. */
internal class Network(
    private val address: ByteArray,
    private val prefixLength: Int,
) {
    operator fun contains(other: InetAddress): Boolean {
        val bytes = other.address
        if (bytes.size != address.size) return false
        return (0 until prefixLength).all { bit ->
            val mask = 0x80 shr (bit % Byte.SIZE_BITS)
            val index = bit / Byte.SIZE_BITS
            (bytes[index].toInt() and mask) == (address[index].toInt() and mask)
        }
    }
}

/** Null unless [text] is like `10.0.0.2` or `10.0.0.0/8`. */
internal fun parseNetwork(text: String): Network? {
    val address = parseAddress(text.substringBefore('/'))?.address
    val maxLength = (address?.size ?: 0) * Byte.SIZE_BITS
    val prefixLength = if ('/' in text) text.substringAfter('/').trim().toIntOrNull() else maxLength
    return if (address != null && prefixLength in 0..maxLength) Network(address, checkNotNull(prefixLength)) else null
}

/** Only accepts numbers, names would be looked up. A port and the zone of an address are ignored. */
internal fun parseAddress(text: String): InetAddress? {
    val trimmed = text.trim().substringBefore('%')
    val address = when {
        trimmed.startsWith('[') -> trimmed.drop(1).substringBefore(']')
        trimmed.count { it == ':' } == 1 -> trimmed.substringBefore(':')
        else -> trimmed
    }
    return if (':' in address) {
        try {
            if (IPV6.matches(address)) InetAddress.getByName(address) else null
        } catch (_: UnknownHostException) {
            null
        }
    } else {
        address
            .split('.')
            .mapNotNull { it.toUByteOrNull()?.toByte() }
            .takeIf { it.size == 4 && address.count { char -> char == '.' } == 3 }
            ?.let { InetAddress.getByAddress(it.toByteArray()) }
    }
}
