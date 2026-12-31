/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import io.ktor.client.HttpClient
import io.ktor.client.engine.apache5.Apache5
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.basicAuth
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.parseUrl
import io.ktor.http.takeFrom
import org.apache.hc.client5.http.DnsResolver
import org.apache.hc.client5.http.config.TlsConfig
import org.apache.hc.core5.http2.HttpVersionPolicy
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Services that count listeners are often several redirects in a row. */
private const val MAX_REDIRECTS = 10
private const val MAX_CONNECTIONS = 200
private const val MAX_CONNECTIONS_PER_HOST = 20
private val REDIRECTS = setOf(301, 302, 303, 307, 308)

/** After the others, only the answer is loaded from the next address. */
private val REDIRECTS_WITH_METHOD = setOf(307, 308)

/** The address leads to a magnet [link], which can't be loaded. The link isn't in the message, as it can have a key. */
class MagnetRedirectException(
    val link: String,
) : IOException("The address leads to a magnet link")

/** The host is the server itself or something in its network. */
class NotPublicException(
    message: String,
) : UnknownHostException(message)

/** A form would be sent to another website, which nobody has asked for. */
class OtherWebsiteException : IOException("The address redirects to another website")

/** Loads addresses that any user can enter, so it never connects to the server itself or to devices in its network. */
class PublicHttp(
    createClient: () -> HttpClient = { createPublicClient() },
) {
    private val http by lazy {
        createClient().config {
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = 10.seconds.inWholeMilliseconds
                // A paused player stops reading for some time.
                socketTimeoutMillis = 5.minutes.inWholeMilliseconds
            }
        }
    }

    /** Follows redirects. Throws an [IOException] or something else that a connection can fail with. */
    suspend fun <T : Any> get(
        address: String,
        configure: HttpRequestBuilder.() -> Unit = {},
        read: suspend (HttpResponse) -> T,
    ): T = request(address, HttpMethod.Get, emptyMap(), configure, read)

    /**
     * The same with another [method]. The [headers] can sign in somebody, so they are only sent to the origin of the [address]. A
     * redirect to another one is followed without them.
     */
    suspend fun <T : Any> request(
        address: String,
        method: HttpMethod,
        headers: Map<String, String>,
        configure: HttpRequestBuilder.() -> Unit = {},
        read: suspend (HttpResponse) -> T,
    ): T {
        val start = parseUrl(address) ?: throw IOException("The address isn't valid")
        var url = start
        var sentMethod = method
        var sentHeaders = headers
        repeat(MAX_REDIRECTS) {
            if (url.protocol != URLProtocol.HTTP && url.protocol != URLProtocol.HTTPS) {
                throw IOException("The address must start with http:// or https://")
            }
            var result: T? = null
            var status = 0
            val next = http
                .prepareRequest(url.withoutUser()) {
                    this.method = sentMethod
                    this.headers[HttpHeaders.UserAgent] = "AnyStream"
                    url.user?.let { basicAuth(it, url.password.orEmpty()) }
                    sentHeaders.forEach { (name, value) -> this.headers[name] = value }
                    configure()
                }.execute { response ->
                    status = response.status.value
                    response.findRedirect(url).also { if (it == null) result = read(response) }
                } ?: return checkNotNull(result)
            val isSameOrigin = next.protocol == start.protocol && next.host.equals(start.host, ignoreCase = true) && next.port == start.port
            if (!isSameOrigin) sentHeaders = sentHeaders.filterKeys { it.equals(HttpHeaders.UserAgent, ignoreCase = true) }
            if (sentMethod != HttpMethod.Get && sentMethod != HttpMethod.Head) {
                if (status !in REDIRECTS_WITH_METHOD) {
                    sentMethod = HttpMethod.Get
                } else if (!isSameOrigin) {
                    throw OtherWebsiteException()
                }
            }
            url = next
        }
        throw IOException("The address redirects too many times")
    }
}

/** Private feeds can have a user name and password in their address. The engine never answers with those. */
private fun Url.withoutUser(): Url =
    URLBuilder(this)
        .apply {
            user = null
            password = null
        }.build()

private fun HttpResponse.findRedirect(url: Url): Url? {
    val location = headers[HttpHeaders.Location]?.takeIf { status.value in REDIRECTS } ?: return null
    if (location.startsWith("magnet:", ignoreCase = true)) throw MagnetRedirectException(location)
    // The parameters can be secrets of this website, and so is the password.
    val next = URLBuilder(url.withoutUser())
        .apply { encodedParameters.clear() }
        .takeFrom(location)
        .build()
    if (next.user != null || !next.isSameWebsite(url)) return next
    return URLBuilder(next)
        .apply {
            user = url.user
            password = url.password
        }.build()
}

/** Also when it only starts to encrypt, unless one of them has a port of its own. */
private fun Url.isSameWebsite(other: Url): Boolean {
    if (host != other.host) return false
    val hasStartedToEncrypt = other.protocol == URLProtocol.HTTP && protocol == URLProtocol.HTTPS
    val usesDefaultPorts = port == protocol.defaultPort && other.port == other.protocol.defaultPort
    return (protocol == other.protocol && port == other.port) || (hasStartedToEncrypt && usesDefaultPorts)
}

/**
 * The name of a host can lead to another address with every question, so the one that is connected to has to be checked.
 *
 * @param isAllowed tests connect to this computer.
 */
internal fun createPublicClient(isAllowed: (InetAddress) -> Boolean = InetAddress::isPublic): HttpClient =
    HttpClient(Apache5) {
        engine {
            dnsResolver = AllowedAddresses(isAllowed)
            configureConnectionManager {
                setMaxConnTotal(MAX_CONNECTIONS)
                setMaxConnPerRoute(MAX_CONNECTIONS_PER_HOST)
                // The socket timeout above isn't used for HTTP/2.
                setDefaultTlsConfig(TlsConfig.custom().setVersionPolicy(HttpVersionPolicy.FORCE_HTTP_1).build())
            }
            // The website could decide how long to wait before that.
            customizeClient { disableAutomaticRetries() }
            // Not every website can handle the offer to continue with TLS.
            customizeRequest { setProtocolUpgradeEnabled(false) }
        }
    }

/** Every connection asks it, also for hosts that are addresses already. */
private class AllowedAddresses(
    private val isAllowed: (InetAddress) -> Boolean,
) : DnsResolver {
    override fun resolve(host: String): Array<InetAddress> =
        InetAddress.getAllByName(host).filter(isAllowed).toTypedArray().ifEmpty {
            throw NotPublicException("$host doesn't have a public address")
        }

    override fun resolveCanonicalHostname(host: String): String = host
}

/** Whether it is an address in the internet. */
internal fun InetAddress.isPublic(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) return false
    val bytes = address.map { it.toInt() and 0xff }
    val (first, second) = bytes
    if (this is Inet4Address) {
        return when (first) {
            0, 127 -> false

            // Shared by the customers of a provider.
            100 -> second !in 64..127

            192 -> second != 0 || bytes[2] != 0

            // For measurements.
            198 -> second !in 18..19

            else -> first < 224
        }
    }
    val words = bytes.chunked(2) { (high, low) -> high shl 8 or low }
    return when {
        // Both lead to an IPv4 address.
        words.take(6) == listOf(0x64, 0xff9b, 0, 0, 0, 0) -> ipv4(12).isPublic()

        words[0] == 0x2002 -> ipv4(2).isPublic()

        // Tunnels.
        words[0] == 0x2001 && words[1] == 0 -> false

        else -> first in 0x20..0x3f
    }
}

private fun InetAddress.ipv4(start: Int): InetAddress = InetAddress.getByAddress(address.copyOfRange(start, start + 4))
