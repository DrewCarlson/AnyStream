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
package anystream.acquisition.download

import io.ktor.http.parseQueryString
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest

private const val MAGNET = "magnet:?"
private const val BASE32 = "abcdefghijklmnopqrstuvwxyz234567"
private const val HASH_LENGTH = 40
private const val MAX_DEPTH = 64

/** What stays of a .torrent file besides its trackers, in the order of the format. */
private val TORRENT_FILE_KEYS = listOf("comment", "created by", "creation date", "encoding", "info", "piece layers")
private val TRACKER_KEYS = listOf("announce", "announce-list")
private const val MAX_DIGITS = 9
private val HASH = Regex("[0-9a-f]{40}|[0-9a-f]{64}")
private val V1_TOPIC = Regex("urn:btih:(?:([0-9a-f]{40})|([a-z2-7]{32}))")
private val V2_TOPIC = Regex("urn:btmh:1220([0-9a-f]{64})")

/** In lower case, and the long hashes of version 2 cut like clients do it. Null when it isn't a hash. */
fun parseTorrentHash(text: String): String? = text.lowercase().takeIf(HASH::matches)?.take(HASH_LENGTH)

/**
 * The hashes that a client can know the torrent of a magnet link by, a link can have one of each version of the
 * protocol. Empty when [link] isn't a single magnet link of a torrent.
 */
fun findMagnetHashes(link: String): Set<String> = findMagnetTopics(link).mapNotNull(::hashOf).toSet()

/** The parts of a magnet link that name its torrent, like "urn:btih:" and a hash. Nothing else is in them. */
internal fun findMagnetTopics(link: String): Set<String> {
    // Clients read one address per line.
    if (!link.startsWith(MAGNET, ignoreCase = true) || link.any { it.isWhitespace() || it.isISOControl() }) return emptySet()
    val parameters = runCatching { parseQueryString(link.drop(MAGNET.length)) }.getOrNull() ?: return emptySet()
    return parameters
        .entries()
        .filter { (name) -> name == "xt" || name.startsWith("xt.") }
        .flatMap { (_, topics) -> topics }
        .map { it.lowercase() }
        .filter { hashOf(it) != null }
        .toSet()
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

/** The same for the content of a .torrent file. Empty when it isn't one. */
fun findTorrentFileHashes(content: ByteArray): Set<String> =
    try {
        BencodeReader(content).findValue("info")?.let { hashInfo(content.copyOfRange(it.first, it.last + 1)) }.orEmpty()
    } catch (_: IllegalArgumentException) {
        emptySet()
    }

/** The name of the file or folder that a .torrent file has. Null when it isn't one. */
internal fun findTorrentFileName(content: ByteArray): String? =
    try {
        BencodeReader(content).findValue("info")?.let { range ->
            val info = content.copyOfRange(range.first, range.last + 1)
            val name = BencodeReader(info).findValue("name")
            // The length stands in front of the text.
            name?.let { info.decodeToString(it.first, it.last + 1).substringAfter(':', "").ifBlank { null } }
        }
    } catch (_: IllegalArgumentException) {
        null
    }

/** The addresses of all trackers, those in the first list are asked first. Null when it isn't a .torrent file. */
internal fun findTorrentFileTrackers(content: ByteArray): List<List<String>>? =
    try {
        val values = BencodeReader(content).findValues()
        val tiers = values["announce-list"]?.let { BencodeReader(content).readTextLists(it) }.orEmpty().filter { it.isNotEmpty() }
        val single = values["announce"]?.let { BencodeReader(content).readTextAt(it) }
        if ("info" in values) tiers.ifEmpty { listOfNotNull(single?.let(::listOf)) } else null
    } catch (_: IllegalArgumentException) {
        null
    }

/** Whether a .torrent file has more than its trackers that a client could connect to. */
internal fun hasOtherAddresses(content: ByteArray): Boolean =
    !(TORRENT_FILE_KEYS + TRACKER_KEYS).containsAll(BencodeReader(content).findValues().keys)

/** The same torrent with these [trackers], and without everything else that a client would connect to. */
internal fun replaceTorrentFileTrackers(
    content: ByteArray,
    trackers: List<List<String>>,
): ByteArray {
    val values = BencodeReader(content).findValues()
    val output = ByteArrayOutputStream()

    fun write(text: String) {
        val bytes = text.encodeToByteArray()
        output.write("${bytes.size}:".encodeToByteArray())
        output.write(bytes)
    }
    output.write('d'.code)
    // The keys have to be sorted.
    trackers.firstOrNull()?.let { tier ->
        write("announce")
        write(tier.first())
    }
    if (trackers.sumOf { it.size } > 1) {
        write("announce-list")
        output.write('l'.code)
        trackers.forEach { tier ->
            output.write('l'.code)
            tier.forEach(::write)
            output.write('e'.code)
        }
        output.write('e'.code)
    }
    for (key in TORRENT_FILE_KEYS) {
        val range = values[key] ?: continue
        write(key)
        // Byte for byte, or it would be another torrent.
        output.write(content, range.first, range.last + 1 - range.first)
    }
    output.write('e'.code)
    return output.toByteArray()
}

private fun hashInfo(info: ByteArray): Set<String> {
    val version = BencodeReader(info).findValue("meta version")?.let { info.decodeToString(it.first, it.last + 1) }
    return buildSet {
        if (BencodeReader(info).findValue("pieces") != null) add(hash("SHA-1", info))
        if (version == "i2e") add(hash("SHA-256", info).take(HASH_LENGTH))
    }
}

private fun hash(
    algorithm: String,
    bytes: ByteArray,
): String = MessageDigest.getInstance(algorithm).digest(bytes).toHexString()

/** Finds values without reading all of them. Throws an [IllegalArgumentException] for broken files, which come from strangers. */
private class BencodeReader(
    private val bytes: ByteArray,
) {
    private var position = 0

    fun findValue(key: String): IntRange? = findValues()[key]

    /** Where the values of the outermost dictionary are. The whole file is read, so that a cut one isn't accepted. */
    fun findValues(): Map<String, IntRange> {
        val found = mutableMapOf<String, IntRange>()
        require(next() == 'd')
        while (peek() != 'e') {
            val name = readText()
            val start = position
            skipValue(depth = 1)
            found[name] = start until position
        }
        position++
        require(position == bytes.size)
        return found
    }

    fun readTextAt(range: IntRange): String {
        position = range.first
        return readText()
    }

    fun readTextLists(range: IntRange): List<List<String>> {
        position = range.first
        return readList { readList { readText() } }
    }

    private fun <T> readList(read: () -> T): List<T> {
        require(next() == 'l')
        val entries = mutableListOf<T>()
        while (peek() != 'e') entries += read()
        position++
        return entries
    }

    private fun skipValue(depth: Int) {
        require(depth <= MAX_DEPTH)
        when (peek()) {
            'i' -> {
                position++
                do {
                    val char = next()
                } while (char != 'e')
            }

            'l', 'd' -> {
                position++
                while (peek() != 'e') skipValue(depth + 1)
                position++
            }

            else -> {
                skipText()
            }
        }
    }

    private fun readText(): String {
        val range = skipText()
        return bytes.decodeToString(range.first, range.last + 1)
    }

    private fun skipText(): IntRange {
        var length = 0
        var digits = 0
        while (true) {
            val char = next()
            if (char == ':') break
            require(char in '0'..'9' && ++digits <= MAX_DIGITS)
            length = length * 10 + (char - '0')
        }
        require(digits > 0 && length <= bytes.size - position)
        val start = position
        position += length
        return start until position
    }

    private fun peek(): Char {
        require(position < bytes.size)
        return bytes[position].toInt().toChar()
    }

    private fun next(): Char = peek().also { position++ }
}
