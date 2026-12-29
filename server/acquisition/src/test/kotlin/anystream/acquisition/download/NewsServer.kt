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

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import kotlin.concurrent.thread

private const val PART_BYTES = 500_000
private const val LINE_BYTES = 128

internal class PostedFile(
    val name: String,
    val bytes: ByteArray,
    /** Starting at 1. */
    val missingParts: Set<Int> = emptySet(),
)

/** Has only the articles of files that a test has posted, and their NZB files by HTTP. Only this computer reaches it. */
internal class NewsServer : AutoCloseable {
    private val address = InetAddress.getLoopbackAddress()
    private val socket = ServerSocket(0, 50, address)
    private val web = HttpServer.create(InetSocketAddress(address, 0), 0)
    private val files = ConcurrentHashMap<String, PostedFile>()
    private val links = ConcurrentHashMap<String, ByteArray>()
    private val lastFile = AtomicInteger()

    val port: Int = socket.localPort

    /** For each article. */
    @Volatile
    var delayMillis = 0L

    /** Whether it ends all connections without an answer. */
    @Volatile
    var isAway = false

    /** For NZB files. */
    @Volatile
    var linkDelayMillis = 0L

    /** How many NZB files were asked for. */
    val linkRequests = AtomicInteger()

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val connection = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                }
                thread(isDaemon = true) {
                    try {
                        connection.use(::answer)
                    } catch (_: SocketException) {
                        // SABnzbd closes them without a word.
                    }
                }
            }
        }
        web.createContext("/") { exchange ->
            linkRequests.incrementAndGet()
            Thread.sleep(linkDelayMillis)
            val nzb = links[exchange.requestURI.path.removePrefix("/")]
            exchange.use {
                it.sendResponseHeaders(if (nzb == null) 404 else 200, nzb?.size?.toLong() ?: -1)
                if (nzb != null) it.responseBody.write(nzb)
            }
        }
        web.start()
    }

    /** @return the NZB file. */
    fun post(files: List<PostedFile>): ByteArray =
        buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb">""")
            files.forEach { file ->
                val id = "file${lastFile.incrementAndGet()}"
                this@NewsServer.files[id] = file
                val time = System.currentTimeMillis() / 1_000 - 86_400
                append("""<file poster="a@example.test" date="$time" subject="&quot;${file.name}&quot; yEnc (1/${file.parts})">""")
                append("<groups><group>alt.test</group></groups><segments>")
                (1..file.parts).forEach { part ->
                    append("""<segment bytes="${file.part(part).size}" number="$part">$id.$part@example.test</segment>""")
                }
                append("</segments></file>")
            }
            append("</nzb>")
        }.encodeToByteArray()

    /** @return the port and path that has the [nzb]. */
    fun link(
        name: String,
        nzb: ByteArray?,
    ): String {
        if (nzb != null) links[name] = nzb
        return "${web.address.port}/$name"
    }

    private fun answer(connection: Socket) {
        if (isAway) return
        val input = connection.getInputStream().bufferedReader()
        val output = connection.getOutputStream()

        fun send(line: String) = output.write("$line\r\n".toByteArray())
        send("200 ready")
        while (true) {
            val line = input.readLine() ?: return
            if (isAway) return
            val id = line.substringAfter('<', "").substringBefore('>')
            when (line.substringBefore(' ').uppercase()) {
                "QUIT" -> {
                    return send("205 bye")
                }

                "BODY", "ARTICLE", "STAT", "HEAD" -> {
                    Thread.sleep(delayMillis)
                    val file = files[id.substringBefore('.')]
                    val part = id.substringAfter('.').substringBefore('@').toIntOrNull() ?: 0
                    when {
                        file == null || part !in 1..file.parts || part in file.missingParts -> {
                            send("430 no such article")
                        }

                        line.startsWith("STAT") -> {
                            send("223 0 <$id>")
                        }

                        line.startsWith("HEAD") -> {
                            send("221 0 <$id>\r\nSubject: x\r\n.")
                        }

                        else -> {
                            send(if (line.startsWith("BODY")) "222 0 <$id>" else "220 0 <$id>\r\nSubject: x\r\n")
                            output.write(file.encode(part))
                        }
                    }
                }

                else -> {
                    send("500 unknown")
                }
            }
            output.flush()
        }
    }

    override fun close() {
        socket.close()
        web.stop(0)
    }
}

private val PostedFile.parts: Int get() = maxOf(1, (bytes.size + PART_BYTES - 1) / PART_BYTES)

private fun PostedFile.part(number: Int): ByteArray = bytes.copyOfRange((number - 1) * PART_BYTES, minOf(number * PART_BYTES, bytes.size))

private fun PostedFile.encode(part: Int): ByteArray {
    val content = part(part)
    val begin = (part - 1) * PART_BYTES
    val out = ByteArrayOutputStream(content.size + content.size / 16)

    fun line(text: String) = out.write("$text\r\n".toByteArray())
    line("=ybegin part=$part total=$parts line=$LINE_BYTES size=${bytes.size} name=$name")
    line("=ypart begin=${begin + 1} end=${begin + content.size}")
    content.forEachIndexed { index, byte ->
        val isStart = index % LINE_BYTES == 0
        if (isStart && index > 0) line("")
        val shifted = (byte + 42) and 0xFF
        when (shifted) {
            0, '\n'.code, '\r'.code, '='.code -> {
                out.write('='.code)
                out.write((shifted + 64) and 0xFF)
            }

            else -> {
                // A single one would end the article.
                if (isStart && shifted == '.'.code) out.write('.'.code)
                out.write(shifted)
            }
        }
    }
    line("")
    line("=yend size=${content.size} part=$part pcrc32=${"%08x".format(crc(content))}")
    line(".")
    return out.toByteArray()
}

private fun crc(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

private fun littleEndian(
    size: Int,
    write: ByteBuffer.() -> Unit,
): ByteArray =
    ByteBuffer
        .allocate(size)
        .order(ByteOrder.LITTLE_ENDIAN)
        .apply(write)
        .array()

/**
 * An archive of RAR 4 that isn't compressed.
 *
 * @param isEncrypted only says so, which is enough to be refused.
 */
internal fun rarOf(
    files: Map<String, ByteArray>,
    isEncrypted: Boolean = false,
): ByteArray {
    val out = ByteArrayOutputStream()

    fun block(
        type: Int,
        flags: Int,
        body: ByteArray,
    ) {
        val head = littleEndian(5) { put(type.toByte()).putShort(flags.toShort()).putShort((7 + body.size).toShort()) } + body
        out.write(littleEndian(2) { putShort(crc(head).toShort()) })
        out.write(head)
    }
    out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
    block(0x73, 0, ByteArray(6))
    files.forEach { (path, content) ->
        val name = path.encodeToByteArray()
        val head = littleEndian(25 + name.size) {
            putInt(content.size).putInt(content.size)
            put(3).putInt(crc(content).toInt()).putInt(0x5A000000)
            put(if (isEncrypted) 29 else 20).put(0x30)
            putShort(name.size.toShort()).putInt(0x81A4).put(name)
        }
        block(0x74, if (isEncrypted) 0x8404 else 0x8000, if (isEncrypted) head + ByteArray(8) { 1 } else head)
        out.write(content)
    }
    block(0x7B, 0x4000, ByteArray(0))
    return out.toByteArray()
}

/** Checksums of a file with one block that replaces a missing one, as the first of PAR2 is only the XOR of all. */
internal fun parityOf(
    name: String,
    content: ByteArray,
    blockBytes: Int = 1_000_000,
): List<PostedFile> {
    fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes)

    fun ByteArray.padded(size: Int) = copyOf((this.size + size - 1) / size * size)
    val start = md5(content.copyOf(minOf(content.size, 16_384)))
    val length = littleEndian(8) { putLong(content.size.toLong()) }
    val id = md5(start + length + name.encodeToByteArray())
    val main = littleEndian(12) { putLong(blockBytes.toLong()).putInt(1) } + id
    val set = md5(main)

    fun packet(
        type: String,
        body: ByteArray,
    ): ByteArray {
        val rest = set + "PAR 2.0\u0000$type".encodeToByteArray().copyOf(16) + body.padded(4)
        return "PAR2\u0000PKT".encodeToByteArray() + littleEndian(8) { putLong(32L + rest.size) } + md5(rest) + rest
    }
    val blocks = (content.indices step blockBytes).map { content.copyOfRange(it, minOf(it + blockBytes, content.size)).copyOf(blockBytes) }
    val parity = ByteArray(blockBytes)
    blocks.forEach { block -> block.forEachIndexed { index, byte -> parity[index] = (parity[index].toInt() xor byte.toInt()).toByte() } }
    val sums = blocks.fold(id) { all, block -> all + md5(block) + littleEndian(4) { putInt(crc(block).toInt()) } }
    val index = packet("Main", main) +
        packet("FileDesc", id + md5(content) + start + length + name.encodeToByteArray()) +
        packet("IFSC", sums) +
        packet("Creator", "AnyStream".encodeToByteArray())
    return listOf(
        PostedFile("$name.par2", index),
        PostedFile("$name.vol0+1.par2", index + packet("RecvSlic", ByteArray(4) + parity)),
    )
}
