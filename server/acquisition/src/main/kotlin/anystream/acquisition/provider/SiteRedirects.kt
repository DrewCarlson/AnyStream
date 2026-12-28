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
package anystream.acquisition.provider

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.fromHttpToGmtDate
import io.ktor.http.takeFrom
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val MAX_REDIRECTS = 5
private val REDIRECTS = setOf(301, 302, 303, 307, 308)

/**
 * Only follows a site to itself or to another one of its known addresses. Else it could send the server to anything in its own
 * network.
 *
 * @param reportTime is told the host of each site that answers, and what time it is there.
 * @param findSites the known addresses of each site, only asked for when one of them redirects.
 */
internal fun createSiteClient(
    engine: HttpClientEngine,
    reportTime: (String, Instant) -> Unit = { _, _ -> },
    findSites: () -> List<List<String>>,
): HttpClient {
    val hosts by lazy { findSites().map { addresses -> addresses.map { Url(it).name }.toSet() } }
    val client = HttpClient(engine) {
        followRedirects = false
        expectSuccess = false
        install(SafePages)
    }
    client.plugin(HttpSend).intercept { request ->
        val start = request.url.build()
        countSiteRequest()
        var call = execute(request)
        call.response.findTime()?.let { reportTime(start.host, it) }
        repeat(MAX_REDIRECTS) {
            val redirect = call.response.findRedirect(request.url.build()) ?: return@intercept call
            val next = redirect.takeIf { it.belongsTo(start, hosts) } ?: return@intercept call
            request.url.takeFrom(next)
            countSiteRequest()
            call = execute(request)
        }
        call
    }
    return client
}

/** The clock of the site, null when it doesn't say it. An answer from a cache has the time at which it was new. */
private fun HttpResponse.findTime(): Instant? {
    val date = headers[HttpHeaders.Date] ?: return null
    val time = runCatching { Instant.fromEpochMilliseconds(date.fromHttpToGmtDate().timestamp) }.getOrNull() ?: return null
    return time + (headers[HttpHeaders.Age]?.toIntOrNull() ?: 0).seconds
}

private fun HttpResponse.findRedirect(url: Url): Url? {
    val location = headers[HttpHeaders.Location]?.takeIf { status.value in REDIRECTS } ?: return null
    return runCatching {
        // The parameters can have a key.
        URLBuilder(url).apply { encodedParameters.clear() }.takeFrom(location).build()
    }.getOrNull()
}

private fun Url.belongsTo(
    start: Url,
    hosts: List<Set<String>>,
): Boolean {
    val isWeb = protocol == URLProtocol.HTTPS || (protocol == URLProtocol.HTTP && start.protocol == URLProtocol.HTTP)
    if (!isWeb || user != null) return false
    val usesUsualPorts = port == protocol.defaultPort && start.port == start.protocol.defaultPort
    val isSamePort = usesUsualPorts || (port == start.port && protocol == start.protocol)
    return isSamePort && (name == start.name || hosts.any { name in it && start.name in it })
}

private val Url.name: String get() = host.lowercase().removePrefix("www.")
