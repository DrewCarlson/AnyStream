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

import anystream.acquisition.download.findMagnetTopics
import anystream.acquisition.download.findTorrentFileTrackers
import anystream.acquisition.download.hasOtherAddresses
import anystream.acquisition.download.replaceTorrentFileTrackers
import io.ktor.http.encodeURLParameter
import io.ktor.http.parseQueryString
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.net.URI

private const val MAGNET = "magnet:"
private const val MAX_TRACKERS = 50
private val TRACKER_PROTOCOLS = setOf("udp", "http", "https", "ws", "wss")

/** Endings that only exist inside a network. */
private val LOCAL_ENDINGS = setOf("local", "localhost", "localdomain", "lan", "home", "box", "internal", "intranet", "corp", "arpa")

/** Knows where names lead to, as also one in the internet can be the name of a device in the own network. */
fun interface HostCheck {
    /** False when nobody knows. The answer can be another one when the client asks for it later. */
    suspend fun isInOwnNetwork(host: String): Boolean
}

internal fun isMagnetLink(link: String): Boolean = link.startsWith(MAGNET, ignoreCase = true)

/**
 * The link with only its hashes, name and trackers. Sites could add other addresses for the client to load, and trackers
 * inside the own network. Null when it isn't the link of a torrent.
 */
internal suspend fun cleanMagnetLink(
    link: String,
    hosts: HostCheck,
): String? {
    // Written again from what was understood, as a decoded topic could have further parameters.
    val topics = findMagnetTopics(link).ifEmpty { return null }
    val parameters = parseQueryString(link.substringAfter('?')).entries().map { (name, values) -> name.substringBefore('.') to values }

    fun find(name: String): List<String> = parameters.filter { it.first == name }.flatMap { it.second }.distinct()

    val names = find("dn").take(1)
    val trackers = find("tr").findPublicTrackers(hosts)
    val parts = topics.map { "xt=$it" } +
        names.map { "dn=${it.encodeURLParameter()}" } +
        trackers.map { "tr=${it.encodeURLParameter()}" }
    return parts.joinToString("&", prefix = "magnet:?")
}

/**
 * The content of a .torrent file with only what is needed to load it. Sites could add the same addresses as to a magnet link.
 * Null when it isn't one.
 */
internal suspend fun cleanTorrentFile(
    content: ByteArray,
    hosts: HostCheck,
): ByteArray? {
    val tiers = findTorrentFileTrackers(content) ?: return null
    val public = tiers
        .flatten()
        .distinct()
        .findPublicTrackers(hosts)
        .toSet()
    // The same file as the one of the site when there is nothing to take out.
    if (public.containsAll(tiers.flatten()) && !hasOtherAddresses(content)) return content
    return replaceTorrentFileTrackers(content, tiers.map { tier -> tier.filter { it in public } }.filter { it.isNotEmpty() })
}

private suspend fun List<String>.findPublicTrackers(hosts: HostCheck): List<String> {
    val named = filter(::isPublicTracker).take(MAX_TRACKERS)
    val own = coroutineScope {
        named
            .mapNotNull { URI(it).host }
            .distinct()
            .map { host -> async { host.takeIf { hosts.isInOwnNetwork(it) } } }
            .awaitAll()
            .filterNotNull()
            .toSet()
    }
    return named.filter { URI(it).host !in own }
}

/** Trackers have names, so everything that is only a number is left out. */
private fun isPublicTracker(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    val labels = uri.host
        ?.lowercase()
        ?.trimEnd('.')
        ?.split('.')
        .orEmpty()
    val ending = labels.lastOrNull().orEmpty()
    return uri.scheme?.lowercase() in TRACKER_PROTOCOLS &&
        labels.size > 1 &&
        ending.firstOrNull()?.isLetter() == true &&
        ending !in LOCAL_ENDINGS
}
