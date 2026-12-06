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
package anystream.service.user

import anystream.util.secureRandom
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Instant

private const val ALGORITHM = "HmacSHA1"
private const val CODE_LENGTH = 6
private const val CODE_COUNT = 1_000_000
private const val STEP_SECONDS = 30

/** The clocks of the server and the device can differ by this many steps. */
private const val TOLERATED_STEPS = 1

private const val BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
private const val BASE32_BITS = 5

/** Counts the 30 seconds since 1970, each has its own code. */
internal fun timeStep(time: Instant): Long = time.epochSeconds.floorDiv(STEP_SECONDS)

/** The code of RFC 4226, which RFC 6238 uses with the [timeStep] as [counter]. */
internal fun oneTimeCode(
    key: ByteArray,
    counter: Long,
): String {
    val mac = Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(key, ALGORITHM)) }
    val hash = mac.doFinal(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(counter).array())
    val offset = hash.last().toInt() and 0x0F
    val number = ByteBuffer.wrap(hash).getInt(offset) and Int.MAX_VALUE
    return (number % CODE_COUNT).toString().padStart(CODE_LENGTH, '0')
}

/** The step that [code] belongs to, null when it is wrong or too old. */
internal fun findTimeStep(
    secret: String,
    code: String,
    time: Instant,
): Long? {
    val key = decodeBase32(secret)
    val current = timeStep(time)
    return (current - TOLERATED_STEPS..current + TOLERATED_STEPS).firstOrNull { step ->
        MessageDigest.isEqual(oneTimeCode(key, step).encodeToByteArray(), code.encodeToByteArray())
    }
}

internal fun isOneTimeCode(code: String): Boolean = code.length == CODE_LENGTH && code.all { it in '0'..'9' }

/** Each character has 5 random bits. */
internal fun randomBase32(length: Int): String = CharArray(length) { BASE32.random(secureRandom) }.concatToString()

internal fun decodeBase32(text: String): ByteArray {
    val bytes = ByteBuffer.allocate(text.length * BASE32_BITS / Byte.SIZE_BITS)
    var buffer = 0
    var bits = 0
    text.forEach { char ->
        buffer = (buffer shl BASE32_BITS) or BASE32.indexOf(char)
        bits += BASE32_BITS
        if (bits >= Byte.SIZE_BITS) {
            bits -= Byte.SIZE_BITS
            bytes.put((buffer shr bits).toByte())
        }
    }
    return bytes.array()
}
