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
import kotlinx.coroutines.flow.Flow

private const val MAX_SERVERS = 20
private const val MAX_URLS = 6

private val ID_FORMAT = Regex("[A-Za-z0-9-]{1,40}")
private val PATH_FORMAT = Regex("(/[A-Za-z0-9._~-]{1,40}){0,4}")
private val HOST_FORMAT = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}|[0-9a-fA-F:.]*:[0-9a-fA-F:.]*")
private val LINK_LOCAL_FORMAT = Regex("fe[89ab][0-9a-f]:.*", RegexOption.IGNORE_CASE)

/** A server in the local network. Every device there can announce one, so it doesn't have to be what it says. */
data class DiscoveredServer(
    val name: String,
    /** Where it may be reached, in the order to try them. Never empty. */
    val urls: List<String>,
)

fun interface ServerDiscovery {
    /** Searches the local network while it is collected. Finds nothing when that isn't possible or allowed. */
    fun servers(): Flow<List<DiscoveredServer>>
}

/** One announcement, a server makes one in each of its networks. */
internal data class FoundServer(
    val id: String?,
    val name: String,
    val port: Int,
    val path: String,
    val publicUrl: String?,
    val hosts: List<String>,
)

/**
 * @param hosts IP addresses.
 * @param text the TXT record.
 * @return null when nothing can be reached with it.
 */
internal fun readAnnouncement(
    serviceName: String,
    port: Int,
    hosts: List<String>,
    text: Map<String, String>,
): FoundServer? {
    if (port !in 1..65535) return null
    // Link-local addresses are useless without the network interface, which URLs can't contain.
    val usableHosts = hosts.filter { HOST_FORMAT.matches(it) && !LINK_LOCAL_FORMAT.matches(it) }
    val publicUrl = ServerAnnouncement.cleanUrl(text[ServerAnnouncement.PUBLIC_URL])
    if (usableHosts.isEmpty() && publicUrl == null) return null
    return FoundServer(
        id = text[ServerAnnouncement.ID]?.takeIf(ID_FORMAT::matches),
        name = ServerAnnouncement.cleanName(text[ServerAnnouncement.NAME] ?: serviceName),
        port = port,
        path = text[ServerAnnouncement.PATH]?.trimEnd('/')?.takeIf(PATH_FORMAT::matches).orEmpty(),
        publicUrl = publicUrl,
        hosts = usableHosts,
    )
}

/** Combines the addresses of each server. One that only pretends to have the same id stays apart. */
internal fun Collection<FoundServer>.toServers(): List<DiscoveredServer> =
    groupBy { it.copy(hosts = emptyList()) }
        .map { (server, announcements) ->
            val hosts = announcements.flatMap { it.hosts }.distinct().sortedBy { ':' in it }
            val localUrls = hosts.map { host ->
                "http://${if (':' in host) "[$host]" else host}:${server.port}${server.path}"
            }
            // The public one also works on the way and is usually encrypted.
            DiscoveredServer(server.name, (listOfNotNull(server.publicUrl) + localUrls).distinct().take(MAX_URLS))
        }.sortedWith(compareBy({ it.name.lowercase() }, { it.urls.first() }))
        .take(MAX_SERVERS)

/** Reads the pairs of a TXT record. Each starts with its length, and only the first one of a key counts. */
internal fun readTextRecord(record: ByteArray): Map<String, String> =
    buildMap {
        var start = 0
        while (start < record.size) {
            val end = start + 1 + (record[start].toInt() and 0xFF)
            if (end > record.size) break
            val pair = record.decodeToString(start + 1, end)
            val key = pair.substringBefore('=').lowercase()
            if ('=' in pair && key !in this) put(key, pair.substringAfter('='))
            start = end
        }
    }

/** Reads the IP address of a `sockaddr` of Apple systems. */
internal fun readSocketAddress(bytes: ByteArray): String? {
    val family = bytes.getOrNull(1)?.toInt()
    return when {
        family == 2 && bytes.size >= 8 -> {
            (4..7).joinToString(".") { bytes[it].toUByte().toString() }
        }

        family == 30 && bytes.size >= 24 -> {
            (8..22 step 2).joinToString(":") {
                (bytes[it].toUByte().toInt() * 256 + bytes[it + 1].toUByte().toInt()).toString(16)
            }
        }

        else -> {
            null
        }
    }
}
