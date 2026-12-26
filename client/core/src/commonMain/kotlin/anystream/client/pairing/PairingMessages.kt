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
package anystream.client.pairing

import io.ktor.util.sha256
import kotlin.io.encoding.Base64

private const val BLOCK_BYTES = 64
private val BASE64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

/**
 * Writes the line of a phone, with a proof that it knows [secret]. It isn't encrypted, as it only contains what is useless to
 * others.
 */
internal fun writeMessage(
    secret: String,
    message: String,
): String = "${proof(secret, message)} $message"

/** Null when it doesn't come from somebody who knows [secret]. */
internal fun readMessage(
    secret: String,
    line: String,
): String? {
    val message = line.substringAfter(' ', missingDelimiterValue = "")
    val expected = proof(secret, message)
    val actual = line.substringBefore(' ')
    // Takes the same time for every wrong one.
    val differences = if (actual.length !=
        expected.length
    ) {
        1
    } else {
        actual.indices.fold(0) { sum, i -> sum or (actual[i].code xor expected[i].code) }
    }
    return message.takeIf { differences == 0 }
}

private fun proof(
    secret: String,
    message: String,
): String = BASE64.encode(hmacSha256(secret.encodeToByteArray(), message.encodeToByteArray()))

/** As in RFC 2104, for keys up to the size of a block. */
internal fun hmacSha256(
    key: ByteArray,
    message: ByteArray,
): ByteArray {
    require(key.size <= BLOCK_BYTES)

    fun pad(value: Int) = ByteArray(BLOCK_BYTES) { ((key.getOrNull(it)?.toInt() ?: 0) xor value).toByte() }
    return sha256(pad(0x5c) + sha256(pad(0x36) + message))
}
