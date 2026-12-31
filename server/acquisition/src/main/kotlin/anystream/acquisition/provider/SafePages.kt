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

import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray

/** Of what the search library reads, larger pages are refused by it. */
private const val MAX_PAGE_BYTES = 10L * 1024 * 1024

/** Longer than any name, number or key. */
private const val MAX_RUN = 500

/** The answers of an API can have a token for the next requests, and are read faster. */
private const val MAX_JSON_RUN = 4000

/**
 * Cuts endless words and gaps in the answers of sites. Reading a page takes time that grows with the square of their length, and
 * can't be stopped.
 */
internal val SafePages = createClientPlugin("SafePages") {
    transformResponseBody { _, content, requestedType ->
        if (requestedType.type != ByteReadChannel::class) return@transformResponseBody null
        ByteReadChannel(shortenRuns(content.readBuffer(MAX_PAGE_BYTES + 1).readByteArray()))
    }
}

internal fun shortenRuns(page: ByteArray): ByteArray {
    val shortened = ByteArray(page.size)
    val isJson = page.firstOrNull { kindOf(it.toInt().toChar()) != 2 }?.let { it.toInt().toChar() in "{[" } == true
    val maxRun = if (isJson) MAX_JSON_RUN else MAX_RUN
    var size = 0
    var kind = 0
    var run = 0
    for (byte in page) {
        val present = kindOf(byte.toInt().toChar())
        run = if (present == kind) run + 1 else 1
        kind = present
        if (kind == 0 || run <= maxRun) shortened[size++] = byte
    }
    return if (size == page.size) page else shortened.copyOf(size)
}

/** 1 for a part of a word or number, 2 for a gap, and 0 for everything else, which ends both. */
private fun kindOf(char: Char): Int =
    when (char) {
        in 'a'..'z', in 'A'..'Z', in '0'..'9', '_', '.', ',', ':', '-' -> 1
        ' ', '\t', '\n', '\r', '\u000B', '\u000C' -> 2
        else -> 0
    }
