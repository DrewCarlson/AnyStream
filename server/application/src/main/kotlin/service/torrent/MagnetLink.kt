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
package anystream.service.torrent

import io.ktor.http.parseQueryString
import java.math.BigInteger

private const val MAGNET = "magnet:?"
private const val BASE32 = "abcdefghijklmnopqrstuvwxyz234567"
private const val HASH_LENGTH = 40
private val HASH = Regex("[0-9a-f]{$HASH_LENGTH}")
private val V1_TOPIC = Regex("urn:btih:(?:([0-9a-f]{40})|([a-z2-7]{32}))")
private val V2_TOPIC = Regex("urn:btmh:1220([0-9a-f]{64})")

/** As qBittorrent writes it. Null when it isn't one, above all for "all", which qBittorrent takes for every torrent. */
internal fun parseTorrentHash(text: String): String? = text.lowercase().takeIf(HASH::matches)

/**
 * The hashes that qBittorrent can know the torrent of a magnet link by, a link can have one of each version of the
 * protocol. Empty when [url] isn't a single magnet link of a torrent.
 */
internal fun findMagnetHashes(url: String): List<String> {
    // qBittorrent reads one address per line.
    if (!url.startsWith(MAGNET, ignoreCase = true) || url.any { it.isWhitespace() || it.isISOControl() }) return emptyList()
    val parameters = runCatching { parseQueryString(url.drop(MAGNET.length)) }.getOrNull() ?: return emptyList()
    return parameters
        .entries()
        .filter { (name) -> name == "xt" || name.startsWith("xt.") }
        .flatMap { (_, topics) -> topics }
        .mapNotNull { hashOf(it.lowercase()) }
        .distinct()
}

private fun hashOf(topic: String): String? {
    V2_TOPIC.matchEntire(topic)?.let { return it.groupValues[1].take(HASH_LENGTH) }
    val (hex, base32) = V1_TOPIC.matchEntire(topic)?.destructured ?: return null
    return hex.ifEmpty { base32ToHex(base32) }
}

private fun base32ToHex(text: String): String =
    text
        .fold(BigInteger.ZERO) { number, char -> number.shiftLeft(5).add(BASE32.indexOf(char).toBigInteger()) }
        .toString(16)
        .padStart(HASH_LENGTH, '0')
