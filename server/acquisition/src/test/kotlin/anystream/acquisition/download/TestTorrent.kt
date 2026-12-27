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

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Arrays
import kotlin.random.Random

private const val PIECE = 16_384

internal class TestTorrentFile(
    /** With slashes, without the name of the torrent. */
    val path: String,
    val content: ByteArray,
)

/** A torrent with real hashes for its content. Version 2 needs its files in the order of their paths. */
internal class TestTorrent(
    val name: String,
    val files: List<TestTorrentFile>,
    isPrivate: Boolean = false,
    /** For version 1 and 2 of the protocol. */
    isHybrid: Boolean = false,
    hasVersion1: Boolean = true,
) {
    private val hasVersion2 = isHybrid || !hasVersion1
    private val info: ByteArray = bencode(
        buildMap {
            put("name", name)
            put("piece length", PIECE)
            if (isPrivate) put("private", 1)
            if (hasVersion1) {
                put("pieces", pieces(isHybrid))
                put("files", fileList(isHybrid))
            }
            if (hasVersion2) {
                put("meta version", 2)
                put("file tree", fileTree())
            }
        },
    )
    val hash: String = digest("SHA-1", info).toHexString()
    val hashV2: String = digest("SHA-256", info).toHexString()
    val content: ByteArray = bencode(
        buildMap {
            put("info", RawBencode(info))
            if (hasVersion2) {
                val layers = files.filter { it.content.size > PIECE }.associate { rootOf(it) to join(leavesOf(it)) }
                put("piece layers", layers)
            }
        },
    )
    val magnetLink: String = "magnet:?xt=urn:btih:$hash"
    val magnetLinkV2: String = "magnet:?xt=urn:btmh:1220$hashV2"

    /** Files of a hybrid torrent start with a new piece. */
    private fun paddingAfter(index: Int): Int = if (index == files.lastIndex) 0 else (-files[index].content.size).mod(PIECE)

    private fun pieces(isHybrid: Boolean): ByteArray {
        val data = join(files.flatMapIndexed { index, file -> listOf(file.content, ByteArray(if (isHybrid) paddingAfter(index) else 0)) })
        return join(data.chunks().map { digest("SHA-1", it) })
    }

    private fun fileList(isHybrid: Boolean): List<Any> =
        files.flatMapIndexed { index, file ->
            val padding = if (isHybrid) paddingAfter(index) else 0
            listOfNotNull(
                mapOf("length" to file.content.size, "path" to file.path.split('/')),
                if (padding == 0) null else mapOf("attr" to "p", "length" to padding, "path" to listOf(".pad", "$padding")),
            )
        }

    private fun fileTree(): Map<String, Any> {
        val root = sortedMapOf<String, Any>()
        files.forEach { file ->
            var folder: MutableMap<String, Any> = root
            file.path.split('/').forEach { name ->
                @Suppress("UNCHECKED_CAST")
                folder = folder.getOrPut(name) { sortedMapOf<String, Any>() } as MutableMap<String, Any>
            }
            folder[""] = mapOf("length" to file.content.size, "pieces root" to rootOf(file))
        }
        return root
    }

    private fun leavesOf(file: TestTorrentFile): List<ByteArray> = file.content.chunks().map { digest("SHA-256", it) }

    private fun rootOf(file: TestTorrentFile): ByteArray {
        var level = leavesOf(file)
        while (level.size.countOneBits() != 1) level = level + ByteArray(32)
        while (level.size > 1) level = level.chunked(2) { (left, right) -> digest("SHA-256", left + right) }
        return level.single()
    }
}

/** The same content every time, which nothing can compress. */
internal fun randomBytes(
    size: Int,
    seed: Int = size,
): ByteArray = Random(seed).nextBytes(size)

private class RawBencode(
    val bytes: ByteArray,
)

private fun bencode(value: Any): ByteArray =
    when (value) {
        is RawBencode -> {
            value.bytes
        }

        is Int -> {
            "i${value}e".toByteArray()
        }

        is ByteArray -> {
            "${value.size}:".toByteArray() + value
        }

        is String -> {
            bencode(value.toByteArray())
        }

        is List<*> -> {
            join(listOf("l".toByteArray()) + value.map { bencode(it!!) } + "e".toByteArray())
        }

        is Map<*, *> -> {
            val entries = value.entries.map { (key, content) -> (key as? ByteArray ?: (key as String).toByteArray()) to bencode(content!!) }
            val sorted = entries.sortedWith { (a), (b) -> Arrays.compareUnsigned(a, b) }
            join(listOf("d".toByteArray()) + sorted.flatMap { (key, content) -> listOf(bencode(key), content) } + "e".toByteArray())
        }

        else -> {
            error("Not supported")
        }
    }

private fun ByteArray.chunks(): List<ByteArray> = (indices step PIECE).map { copyOfRange(it, minOf(it + PIECE, size)) }

private fun join(parts: List<ByteArray>): ByteArray = ByteArrayOutputStream().apply { parts.forEach(::write) }.toByteArray()

private fun digest(
    algorithm: String,
    bytes: ByteArray,
): ByteArray = MessageDigest.getInstance(algorithm).digest(bytes)
