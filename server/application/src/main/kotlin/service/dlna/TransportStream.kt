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

import anystream.service.stream.PlayerSession
import anystream.service.stream.StreamPlan
import anystream.service.stream.StreamService
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.inputStream
import kotlin.time.Duration

private const val PACKET_SIZE = 188
private const val BUFFER_SIZE = 256 * PACKET_SIZE
private const val SYNC_BYTE: Byte = 0x47
private const val PID_COUNT = 0x2000

/**
 * Numbers the packets of joined MPEG-TS files continuously. Each file starts from the beginning, which players take for
 * lost packets.
 */
internal class PacketNumbers {
    private val lastNumbers = IntArray(PID_COUNT) { -1 }

    /** Changes the first [length] bytes of [packets], which start with a packet. */
    fun renumber(
        packets: ByteArray,
        length: Int,
    ) {
        for (start in 0..length - PACKET_SIZE step PACKET_SIZE) {
            if (packets[start] != SYNC_BYTE) continue
            val pid = ((packets[start + 1].toInt() and 0x1F) shl 8) or (packets[start + 2].toInt() and 0xFF)
            val control = packets[start + 3].toInt()
            val hasPayload = (control and 0x10) != 0
            // Packets without a payload repeat the last number.
            val number = if (hasPayload) (lastNumbers[pid] + 1) and 0xF else lastNumbers[pid].coerceAtLeast(0)
            lastNumbers[pid] = number
            packets[start + 3] = ((control and 0xF0) or number).toByte()
        }
    }
}

/** Sends the segments of [session] as one stream while they are converted, until it ends or can't continue. */
internal suspend fun ByteWriteChannel.writeSegments(
    streamService: StreamService,
    session: PlayerSession,
    plan: StreamPlan,
    startAt: Duration,
) {
    val mediaLinkId = session.state.mediaLinkId
    val numbers = PacketNumbers()
    val buffer = ByteArray(BUFFER_SIZE)
    for (index in plan.segmentAt(startAt)..plan.lastSegment) {
        val name = "$mediaLinkId-$index.${plan.segmentExtension}"
        val segment = streamService.getFilePathForSegment(mediaLinkId, session.token, name) ?: return
        writeSegment(segment, buffer, numbers, session.activity::addSent)
    }
}

private suspend fun ByteWriteChannel.writeSegment(
    segment: Path,
    buffer: ByteArray,
    numbers: PacketNumbers,
    onSent: (bytes: Long) -> Unit,
) {
    withContext(Dispatchers.IO) { segment.inputStream() }.use { input ->
        while (true) {
            val length = withContext(Dispatchers.IO) { input.readNBytes(buffer, 0, buffer.size) }
            if (length == 0) return
            numbers.renumber(buffer, length)
            writeFully(buffer, 0, length)
            flush()
            onSent(length.toLong())
        }
    }
}
